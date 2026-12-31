import java.util.Map;

public class 擇名器 {
    private static final String[] NAME_FIELDS = {
        "name:zh-Hant","name:zh","name:ko-Hani","name","name:zh-Hans","name:ja"
    };
    /**
     * 擇漢字佔比最高者為名。若佔比相等，則字段在前者勝。
     */
    public static String[] 擇名(Map<String, Object> tags) {
        String bestOpt = null, bestName = null;
        double bestRatio = -1.0;
        for (String field : NAME_FIELDS) {
            Object name = tags.get(field);
            if (name == null) {
                continue;
            }
            String nameStr = name.toString();
            double ratio = 漢字率(nameStr);
            // Strictly greater: ties retain the earlier field.
            if (ratio > bestRatio) {
                bestRatio = ratio;
                bestOpt = field;
                bestName = nameStr;
            }
        }
        return new String[]{bestOpt, bestName};
    }
    /**
     * 算漢字佔比。不計空格和符號。
     * Calculate the proportion of Han characters.
     * Space is excluded from the denominator.
     */
    public static double 漢字率(String text) {
        if (text == null || text.isEmpty()) {
            return 0.0;
        }
        int total = 0, han = 0;
        for (int cp : text.codePoints().toArray()) {
            int ctype = Character.getType(cp);
            if (Character.isWhitespace(cp) || Character.isISOControl(cp) ||
                ctype == Character.CONNECTOR_PUNCTUATION ||
                ctype == Character.DASH_PUNCTUATION ||
                ctype == Character.START_PUNCTUATION ||
                ctype == Character.END_PUNCTUATION ||
                ctype == Character.INITIAL_QUOTE_PUNCTUATION ||
                ctype == Character.FINAL_QUOTE_PUNCTUATION ||
                ctype == Character.OTHER_PUNCTUATION ||
                ctype == Character.MATH_SYMBOL ||
                ctype == Character.CURRENCY_SYMBOL ||
                ctype == Character.MODIFIER_SYMBOL ||
                ctype == Character.OTHER_SYMBOL ||
                ctype == Character.FORMAT
            ) {
                continue;
            }
            total++;
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                han++;
            }
        }
        return total == 0 ? 0.0 : (double) han / total;
    }
}