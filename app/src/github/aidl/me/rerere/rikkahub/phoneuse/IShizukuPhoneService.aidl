package me.rerere.rikkahub.phoneuse;

import android.os.ParcelFileDescriptor;

interface IShizukuPhoneService {
    // Shizuku sends its own transaction when removing a UserService.
    void destroy() = 16777114;
    int ping() = 0;
    ParcelFileDescriptor dumpWindowHierarchyXml() = 1;
    ParcelFileDescriptor takeScreenshotPng() = 2;
    boolean injectGesture(float fromX, float fromY, float toX, float toY, long durationMs, int targetUid) = 3;
    boolean injectKeyEvent(int keyCode, int metaState, int targetUid) = 4;
    boolean injectPinFromPipe(long requestId, in ParcelFileDescriptor pinReadFd, int length, int systemUiUid) = 5;
    boolean injectAsciiText(String text) = 6;
    boolean launchComponent(String componentName) = 7;
    int getPackageUid(String packageName) = 8;
    String[] getVisibleWindowPackages() = 9;
    oneway void cancelPinInjection(long requestId) = 10;
    boolean isSimChallengeAbsent() = 11;
    boolean setClipboardText(String label, String text) = 12;
    boolean clearClipboardIfLabelMatches(String label) = 13;
    boolean isBouncerExplicitlyHidden() = 14;
}
