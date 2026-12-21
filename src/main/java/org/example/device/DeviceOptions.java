package org.example.device;

/**
 * @param serial     adb serial of a running emulator or phone to use, or null
 * @param avd        name of an emulator image to start when nothing is running, or null for the first one found
 * @param monkeyEvents number of random UI events to send (0 disables)
 * @param settleSec  seconds to let the app run after launch before checking it
 * @param showWindow open the emulator window instead of running it headless
 * @param deepLinks  most deep links from the app's manifest to open on the device (0 disables)
 * @param tourTaps   most on-screen elements to tap on the first screen to visit its pages (0 disables)
 */
public record DeviceOptions(String serial, String avd, int monkeyEvents, int settleSec, boolean showWindow,
                            int deepLinks, int tourTaps) {
    public DeviceOptions(String serial, String avd, int monkeyEvents, int settleSec, boolean showWindow) {
        this(serial, avd, monkeyEvents, settleSec, showWindow, 30, 12);
    }

    public static DeviceOptions defaults() {
        return new DeviceOptions(null, null, 100, 15, false);
    }
}
