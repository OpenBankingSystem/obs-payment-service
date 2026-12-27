package ua.obs.payment.domain;

/** Ukrainian electronic IBAN format and ISO 13616 checksum validation. */
public final class UkrainianIban {
    private UkrainianIban() { }

    /** Accepts the electronic form only: UA followed by 27 ASCII digits. */
    public static boolean isValid(String electronicForm) {
        if (electronicForm == null || electronicForm.length() != 29
                || electronicForm.charAt(0) != 'U' || electronicForm.charAt(1) != 'A') return false;
        for (int i = 2; i < electronicForm.length(); i++) {
            char digit = electronicForm.charAt(i);
            if (digit < '0' || digit > '9') return false;
        }
        int checkDigits = (electronicForm.charAt(2) - '0') * 10 + electronicForm.charAt(3) - '0';
        if (checkDigits < 2 || checkDigits > 98) return false;

        int remainder = 0;
        for (int i = 4; i < electronicForm.length(); i++) {
            remainder = (remainder * 10 + electronicForm.charAt(i) - '0') % 97;
        }
        // Moving UA to the end and expanding U=30, A=10 produces 3010.
        remainder = (remainder * 10_000 + 3010) % 97;
        return (remainder * 100 + checkDigits) % 97 == 1;
    }

    /** Converts an ASCII space-separated, optionally lowercase IBAN into a validated electronic form. */
    public static String normalize(String input) {
        if (input == null) throw new IllegalArgumentException("Ukrainian IBAN is required");
        var normalized = new StringBuilder(29);
        for (int i = 0; i < input.length(); i++) {
            char character = input.charAt(i);
            if (character == ' ') continue;
            normalized.append(character == 'u' ? 'U' : character == 'a' ? 'A' : character);
        }
        String electronicForm = normalized.toString();
        if (!isValid(electronicForm)) throw new IllegalArgumentException("Invalid Ukrainian IBAN");
        return electronicForm;
    }

    /** Returns the six-digit Ukrainian bank identifier from a valid electronic IBAN. */
    public static String bankCode(String validIban) {
        if (!isValid(validIban)) throw new IllegalArgumentException("Invalid Ukrainian IBAN");
        return validIban.substring(4, 10);
    }
}
