package org.example.model;

/** Which part of the product a result belongs to. */
public enum Platform {
    WEB("Web (desktop)"), MOBILE_WEB("Mobile web"), APP("Mobile app build"), DEVICE("App running on emulator/device");

    private final String label;

    Platform(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
