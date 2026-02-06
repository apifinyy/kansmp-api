package me.apifiny.kansmpapi.addon.bloodlines;

public enum BloodlineType {
    VAMPIRE,
    WEREWOLF,
    HUMAN;

    public static BloodlineType fromString(String s) {
        if (s == null) return null;
        return switch (s.trim().toLowerCase()) {
            case "vampire" -> VAMPIRE;
            case "werewolf" -> WEREWOLF;
            case "human" -> HUMAN;
            default -> null;
        };
    }

    public String asString() {
        return name().toLowerCase();
    }
}
