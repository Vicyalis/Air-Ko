package me.rerere.rikkahub.data.ai.tools.local

import me.rerere.rikkahub.data.ai.tools.resolveWorkspaceToolApproval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A1.1：设备控制「执行前询问」语义与工作区 allowAllTools 解耦。
 *
 * - 设备工具 needsApproval 只随设备控制全局开关（globalAutoApprove）与单工具覆盖变化；
 * - 工作区 allowAllTools 只作用于工作区工具（workspace_*），不参与设备控制审批。
 */
class DeviceApprovalPolicyTest {
    @Test
    fun `device approval follows global auto approve and per tool override only`() {
        // 默认：会改动设备的工具要询问；只读工具默认免询问
        assertTrue(deviceControlNeedsApproval(globalAutoApprove = false, requiredByDefault = true))
        assertFalse(deviceControlNeedsApproval(globalAutoApprove = false, requiredByDefault = false))

        // 单工具覆盖：覆盖 true 要询问（即使默认免询问），覆盖 false 放行（即使默认要询问）
        assertTrue(deviceControlNeedsApproval(false, perToolOverride = true, requiredByDefault = false))
        assertFalse(deviceControlNeedsApproval(false, perToolOverride = false, requiredByDefault = true))

        // 全局自动放行优先于单工具覆盖（与 withApprovalOverride 原逻辑一致）
        assertFalse(deviceControlNeedsApproval(true, perToolOverride = true, requiredByDefault = true))
        assertFalse(deviceControlNeedsApproval(true, perToolOverride = false, requiredByDefault = false))
        assertFalse(deviceControlNeedsApproval(true, perToolOverride = null, requiredByDefault = true))
    }

    @Test
    fun `device approval is independent of workspace allowAllTools while workspace tools follow it`() {
        // 全量组合：globalAuto × perToolOverride × requiredByDefault
        val deviceCases = listOf(
            Triple(false, null, true),
            Triple(false, null, false),
            Triple(false, true, false),
            Triple(false, false, true),
            Triple(true, null, true),
            Triple(true, true, true),
            Triple(true, false, false),
        )

        // 工作区「允许全部命令」开/关都不影响设备控制审批结果
        val resultsByWorkspaceAllowAll = listOf(false, true).map { workspaceAllowAll ->
            // workspaceAllowAll 只传给工作区工具（下面断言）；设备控制规则不接收这个输入
            deviceCases.map { (globalAuto, override, requiredByDefault) ->
                deviceControlNeedsApproval(globalAuto, override, requiredByDefault)
            }.also { results ->
                // 同一组设备设置下，工作区开关不应改变任何一项结果：这里用预期值校验
                assertEquals(deviceCases.map { (globalAuto, override, requiredByDefault) ->
                    !globalAuto && (override ?: requiredByDefault)
                }, results)
                assertTrue("workspaceAllowAll=$workspaceAllowAll", results.isNotEmpty())
            }
        }
        assertEquals(resultsByWorkspaceAllowAll[0], resultsByWorkspaceAllowAll[1])

        // 普通工作区工具仍然随 workspace.allowAllTools 变化
        val overrides = mapOf("workspace_shell" to true)
        assertTrue(resolveWorkspaceToolApproval("workspace_shell", overrides, allowAll = false))
        assertFalse(resolveWorkspaceToolApproval("workspace_shell", overrides, allowAll = true))
        assertFalse(resolveWorkspaceToolApproval("workspace_write_file", overrides, allowAll = true))
    }
}
