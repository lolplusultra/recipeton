package com.recipeton.cookbook.service;

import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.util.ObjectMapperFactory;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deliberately small, deterministic grammar. Never execute arbitrary source brackets. */
public final class RezeptweltPreparation {
    private RezeptweltPreparation() { }
    private static final String NUMBER = "[0-9]+(?:[.,][0-9]+)?";
    private static final String TIME = NUMBER + "\\s*(?:Sekunden?|Sek\\.?|Minuten?|Min\\.?|Stunden?|Std\\.?)(?!\\p{L})";
    private static final String SPEED = "(?:Stufe\\s*" + NUMBER + "|Sanftrührstufe)(?![\\p{L}\\d]|[.,][0-9])";
    private static final String TEMP = "(?:[0-9]+\\s*°\\s*C|Varoma)(?!\\p{L})";
    private static final String TOKEN = "(?:" + TIME + "|" + SPEED + "|" + TEMP + "|Linkslauf(?!\\p{L}))";
    private static final String SEPARATOR = "(?:\\s*/\\s*|\\s+(?:(?:bei|auf|mit|und|im)\\s+)?)";
    private static final Pattern COMMAND = pattern("(?<![\\p{L}\\d.,])" + TIME + "(?:" + SEPARATOR + TOKEN + ")+");
    private static final Pattern TOKENS = pattern(TOKEN);
    // Abbreviation dots and decimal points are not sentence boundaries.
    private static final Pattern BOUNDARY = pattern("(?<!\\bsek)(?<!\\bmin)(?<!\\bstd)(?<!\\bca)[.!?;](?![0-9])");
    private static final Pattern UNSURE = pattern("\\b(?:nicht|kein\\p{L}*|ohne|oder|bis|zwischen|unter|über|mehr\\s+als|weniger\\s+als|ca|circa|etwa|ungefähr|mindestens|höchstens|maximal|optional|gegebenenfalls|ggf|eventuell|wenn|falls|statt|anstatt|alternativ|zweimal|dreimal|mehrfach|wiederholen|je\\s+nach|nach\\s+Bedarf|ansteigend|steigern|Turbo|Knet\\p{L}*|Teigstufe|Rührbesen|Schmetterling|Backofen|Ofen|Umluft)\\b|\\d\\s*(?:x|mal)\\b|[–—−<>≤≥≈~+×÷-]|Symbol im Original");
    private static final Pattern SETTINGS = pattern("\\b(?:Stufe|Sanftrührstufe|Linkslauf|Rechtslauf|Varoma|Turbo|Knet\\p{L}*|Teigstufe|Grad|Celsius|Drehzahl|rpm)\\b|°|" + TIME);
    private static final Pattern ACTION = pattern("\\b(?:zerkleinern|mischen|vermischen|verrühren|rühren|pürieren|hacken|garen|kochen|dünsten|erhitzen|schlagen|aufschlagen|emulgieren|mixen)\\b");
    private static Pattern pattern(String value) { return Pattern.compile(value, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE); }

    public static Result prepare(RecipeDefinition original) {
        Result result = new Result();
        // Detached copy: raw source, original model and original photo stay untouched.
        result.recipe = new ObjectMapperFactory().createInstance(false).convertValue(original, RecipeDefinition.class);
        result.originalDevices = original.getDevices() == null ? Collections.emptyList() : new ArrayList<>(original.getDevices());
        int step = 0;
        if (result.recipe.getRecipeSections() != null) for (RecipeDefinition.RecipeSection section : result.recipe.getRecipeSections()) {
            if (section.getInstructions() == null) continue;
            List<String> instructions = new ArrayList<>();
            for (String text : section.getInstructions()) instructions.add(instruction(text, ++step, result));
            section.setInstructions(instructions);
        }
        result.recipe.setDevices(Collections.singletonList("TM5"));
        List<String> hints = new ArrayList<>(result.recipe.getHints() == null ? Collections.emptyList() : result.recipe.getHints());
        hints.removeIf(h -> h.startsWith("Keine automatischen Motor-, Zeit- oder Heizeinstellungen."));
        hints.add("Rezeptwelt: " + result.commands.size() + " eindeutige Geräteangaben regelbasiert übernommen (ohne KI). Nicht erkannte Angaben selbst einstellen. Mit dem Hinzufügen zur TM5-Auswahl gilt das Rezept als vom Nutzer geprüft; keine automatische Kompatibilitätsprüfung.");
        result.recipe.setHints(hints);
        if (result.recipe.getKeywords() != null) {
            List<String> keywords = new ArrayList<>(result.recipe.getKeywords());
            keywords.remove("Textrezept – manuell einstellen");
            result.recipe.setKeywords(keywords);
        }
        return result;
    }

    private static String instruction(String source, int step, Result result) {
        // Only this grammar may create ASCII command brackets, never source input.
        String text = source.replace('[', '［').replace(']', '］');
        if (text.contains("?")) {
            if (SETTINGS.matcher(text).find()) manualWarning(text, step, result);
            return text;
        }
        Matcher boundary = BOUNDARY.matcher(text);
        StringBuilder prepared = new StringBuilder();
        int start = 0;
        while (boundary.find()) {
            prepared.append(clause(text.substring(start, boundary.start()), step, result));
            prepared.append(text, boundary.start(), boundary.end());
            start = boundary.end();
        }
        prepared.append(clause(text.substring(start), step, result));
        return prepared.toString();
    }

    private static String clause(String text, int step, Result result) {
        Matcher candidate = COMMAND.matcher(text);
        Command command = null;
        int start = 0, end = 0;
        if (!UNSURE.matcher(text).find() && candidate.find()) {
            start = candidate.start(); end = candidate.end();
            command = parse(candidate.group(), step);
            String remaining = text.substring(0, start) + text.substring(end);
            // Any extra settings (including reverse outside the matched span)
            // or a second command make the entire clause manual, not partial.
            if (candidate.find() || SETTINGS.matcher(remaining).find() || text.substring(0, start).matches("(?s).*\\d\\s*[/.,:]?\\s*$") ||
                    (!ACTION.matcher(remaining).find() && !remaining.replaceAll("[\\s［］]", "").isEmpty())) command = null;
        }
        if (command == null) {
            if (SETTINGS.matcher(text).find() || text.contains("Symbol im Original")) {
                manualWarning(text, step, result);
            }
            return text;
        }
        result.commands.add(command);
        return text.substring(0, start) + command.normalized + text.substring(end);
    }

    private static void manualWarning(String text, int step, Result result) {
        Warning warning = new Warning(); warning.step = step; warning.text = text.trim();
        warning.message = "Nicht eindeutig unterstützt: Angaben im Original prüfen und manuell einstellen.";
        result.warnings.add(warning);
    }

    private static Command parse(String source, int step) {
        Command command = new Command(); command.step = step; command.source = source;
        Matcher tokens = TOKENS.matcher(source);
        String speed = null, temperature = null;
        boolean timeSeen = false, reverseSeen = false;
        while (tokens.find()) {
            String token = tokens.group().toLowerCase(Locale.GERMAN);
            if (token.startsWith("stufe") || token.equals("sanftrührstufe")) {
                if (speed != null) return null;
                BigDecimal value = token.equals("sanftrührstufe") ? new BigDecimal("0.3") : new BigDecimal(token.replaceFirst("stufe\\s*", "").replace(',', '.'));
                if (!(value.compareTo(new BigDecimal("0.3")) == 0 || (value.compareTo(new BigDecimal("0.5")) >= 0 && value.compareTo(BigDecimal.TEN) <= 0 && value.multiply(new BigDecimal("2")).stripTrailingZeros().scale() <= 0))) return null;
                speed = value.stripTrailingZeros().toPlainString();
            } else if (token.equals("linkslauf")) {
                if (reverseSeen) return null;
                reverseSeen = true;
            } else if (token.contains("°") || token.equals("varoma")) {
                if (temperature != null) return null;
                if (token.equals("varoma")) temperature = "Varoma";
                else {
                    int value;
                    try { value = Integer.parseInt(token.replaceAll("[^0-9]", "")); }
                    catch (NumberFormatException invalid) { return null; }
                    if (!(value == 37 || (value >= 40 && value <= 120 && value % 5 == 0))) return null;
                    temperature = value + "°C";
                }
            } else {
                if (timeSeen) return null;
                timeSeen = true;
                Matcher number = Pattern.compile(NUMBER).matcher(token); number.find();
                BigDecimal seconds = new BigDecimal(number.group().replace(',', '.'));
                if (token.contains("min")) seconds = seconds.multiply(new BigDecimal("60"));
                if (token.contains("std") || token.contains("stunde")) seconds = seconds.multiply(new BigDecimal("3600"));
                // Conservative subset: whole seconds, at most 99 minutes.
                if (seconds.signum() <= 0 || seconds.compareTo(new BigDecimal("5940")) > 0 || seconds.stripTrailingZeros().scale() > 0) return null;
                command.seconds = seconds.intValueExact();
            }
        }
        if (!timeSeen || speed == null) return null;
        List<String> parts = new ArrayList<>();
        int minutes = command.seconds / 60, seconds = command.seconds % 60;
        parts.add((minutes > 0 ? minutes + " Min." : "") + (minutes > 0 && seconds > 0 ? " " : "") + (seconds > 0 ? seconds + " Sek." : ""));
        if (temperature != null) parts.add(temperature);
        if (reverseSeen) parts.add("Linkslauf");
        parts.add("Stufe " + speed);
        command.normalized = "[" + String.join("/", parts) + "]";
        return command;
    }

    public static class Result {
        public RecipeDefinition recipe;
        public List<String> originalDevices;
        public List<Command> commands = new ArrayList<>();
        public List<Warning> warnings = new ArrayList<>();
    }
    public static class Command { public int step; public String source; public String normalized; public int seconds; }
    public static class Warning { public int step; public String text; public String message; }
}
