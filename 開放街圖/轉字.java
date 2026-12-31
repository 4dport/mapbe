import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class 轉字 {
    private final Map<Integer, Integer> mapping = new HashMap<>();
    /**
     * Load a TSV mapping file.
     * Each line contains: source character<TAB>target character
     */
    public void loadMapping(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Remove UTF-8 BOM if present
                line = line.replace("\uFEFF", "");
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.split("\t", -1);
                if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
                    continue;
                }
                int source = parts[0].codePointAt(0);
                int target = parts[1].codePointAt(0);
                mapping.put(source, target);
            }
        } catch (IOException e) {
            throw new IOException("无法加載映射：" + file, e);
        }
    }
    /**
     * Convert a string using the loaded mapping.
     */
    public String convert(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        text.codePoints().forEach(cp -> {
            int converted = mapping.getOrDefault(cp, cp);
            result.appendCodePoint(converted);
        });
        return result.toString();
    }

    private record RegexRule(Pattern pattern, String replacement) {}
    private final List<RegexRule> regexRules = new ArrayList<>();
    /**
     * Load regex replacement rules from a TSV file.
     */
    public void loadRegexMapping(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                line = line.replace("\uFEFF", "");
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab < 0) {
                    continue;
                }
                String regex = line.substring(0, tab);
                String replacement = line.substring(tab + 1);
                try {
                    regexRules.add(new RegexRule(Pattern.compile(regex), replacement));
                } catch (PatternSyntaxException e) {
                    throw new IOException("Invalid regex in " + file + " at line " + lineNumber + ": " + regex, e);
                }
            }
        }
    }
    /**
     * Apply regex replacement rules in file order.
     */
    public String convertRegex(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        for (RegexRule rule : regexRules) {
            text = rule.pattern().matcher(text).replaceAll(rule.replacement());
        }
        return text;
    }
    private static final Map<String, Double> RADIUS_MAP = Map.ofEntries(
        Map.entry("䣊", 0.1), Map.entry("村", 0.15), Map.entry("町", 0.15),
        Map.entry("鄼", 0.3), Map.entry("鄉", 0.4), Map.entry("鎮", 0.4),
        Map.entry("區", 0.8), Map.entry("縣", 1.2), Map.entry("市", 1.2),
        Map.entry("州", 2.5), Map.entry("郡", 2.4)
    );
    private enum Condition { IN, OUT }
    private static class GeoBoundary {
        double west, east, south, north;
        GeoBoundary(double west, double east, double south, double north) {
            this.west = west;
            this.east = east;
            this.south = south;
            this.north = north;
        }
        boolean contains(double lon, double lat) {
            return lon >= west && lon <= east &&
                   lat >= south && lat <= north;
        }
    }
    private record Rule(Pattern pattern, String replacement, GeoBoundary boundary, Condition condition) {}
    private final List<Rule> rules = new ArrayList<>();
    public void loadGeoMapping(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                line = line.replace("\uFEFF", "");
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] columns = line.split("\t", -1);
                if (columns.length < 4 || columns[0].equals("簡化字")) {
                    continue;
                    // throw new IOException("Invalid TSV columns at " + file + ":" + lineNumber);
                }
                String regex = columns[0];
                String replacement = columns[1];
                String boundaryText = columns[2].trim();
                String conditionText = columns[3].trim();
                try {
                    Pattern pattern = Pattern.compile(regex);
                    GeoBoundary boundary = parseBoundary(boundaryText);
                    Condition condition = parseCondition(conditionText);
                    rules.add(new Rule(pattern, replacement, boundary, condition));
                } catch (PatternSyntaxException e) {
                    throw new IOException("Invalid mapping at " + file + ":" + lineNumber + " - " + line, e);
                }
            }
        }
    }
    private static GeoBoundary parseBoundary(String text) {
        if (text.contains(",")) {
            String[] values = text.split(",", -1);
            if (values.length != 3) {
                throw new IllegalArgumentException("Invalid radius boundary: " + text);
            }
            double lon = Double.parseDouble(values[0].trim()), lat = Double.parseDouble(values[1].trim());
            String level = values[2].trim();
            double radius;
            try {
                radius = Double.parseDouble(level);
            } catch (NumberFormatException e) {
                radius = RADIUS_MAP.getOrDefault(level, 0.5);
            }
            return new GeoBoundary(
                lon - radius, lon + radius,
                lat - radius, lat + radius
            );
        } else {
            String[] values = text.trim().split("\\s+");
            if (values.length != 4) {
                throw new IllegalArgumentException("Invalid rectangular boundary: " + text);
            }
            return new GeoBoundary(Double.parseDouble(values[0]), Double.parseDouble(values[1]), Double.parseDouble(values[2]), Double.parseDouble(values[3]));
        }
    }
    private static Condition parseCondition(String text) {
        return switch (text.toUpperCase()) {
            case "IN", "內", "内" -> Condition.IN;
            case "OUT", "外" -> Condition.OUT;
            default -> throw new IllegalArgumentException(
                "Unknown condition: " + text
            );
        };
    }
    public String geoConvert(String text, double longitude, double latitude) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        for (Rule rule : rules) {
            boolean inside = rule.boundary().contains(longitude, latitude);
            boolean shouldConvert = rule.condition() == Condition.IN ? inside : !inside;
            if (!shouldConvert) {
                continue;
            }
            Matcher matcher = rule.pattern().matcher(text);
            if (matcher.find()) {
                text = matcher.replaceAll(rule.replacement());// Matcher.quoteReplacement(rule.replacement())
            }
        }

        return text;
    }
}