package me.rerere.rikkahub.virtualscreen;

import android.os.IBinder;
import android.view.MotionEvent;
import android.view.Surface;

/**
 * Shizuku UserService 里的虚拟屏服务。
 *
 * Adapted from niki914/zafiro (MIT) — libs/shizuku/.../IShizukuVirtualDisplayService.aidl.
 * Keep destroy() at transaction 16777114 (Shizuku's user-service teardown transaction).
 */
interface IShizukuVirtualDisplayService {
    void registerClient(in IBinder token) = 1;
    int createVirtualDisplay(in Surface surface, int width, int height, int dpi) = 2;
    void releaseDisplay(int displayId) = 3;
    int startApp(int displayId, String packageName) = 4;
    void destroy() = 16777114;
    oneway void injectMotionEvent(int displayId, in MotionEvent event) = 5;
}
