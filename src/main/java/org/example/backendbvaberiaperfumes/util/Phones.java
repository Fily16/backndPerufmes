package org.example.backendbvaberiaperfumes.util;

/** Celulares: «999 888 777», «+51 999888777» y «51-999-888-777» son el mismo. */
public final class Phones {

    private Phones() {}

    /** Celular peruano: 9 digitos que empiezan con 9, con o sin 51 delante. */
    public static boolean isMobile(String s) {
        return s != null && s.replaceAll("[\\s().-]", "").matches("(\\+?51)?9\\d{8}");
    }

    /** Ultimos 9 digitos, o los que haya. */
    public static String key(String s) {
        String d = s == null ? "" : s.replaceAll("\\D", "");
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }

    public static boolean same(String a, String b) { return !key(a).isEmpty() && key(a).equals(key(b)); }
}
