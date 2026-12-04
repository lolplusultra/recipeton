package com.recipeton.cookbook.service;

import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.util.ObjectMapperFactory;
import org.jsoup.parser.Parser;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Collectors;

/** Typed editor for personal copies. Never changes imported sources or USB. */
public final class RecipeEditor {
    private RecipeEditor() { }
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new ObjectMapperFactory().createInstance(false);
    private static final String AMOUNT = "(?:[0-9]+\\s+[0-9]+/[0-9]+|[0-9]+/[0-9]+|[0-9]+(?:[.,][0-9]+)?(?:\\s*[¼½¾⅓⅔⅛⅜⅝⅞])?|[¼½¾⅓⅔⅛⅜⅝⅞])";
    private static final Pattern BRACKETS = Pattern.compile("\\[[^\\[\\]]*]");
    private static final Pattern TIME = Pattern.compile("(?i)^(?:(\\d+)\\s*Std\\.?\\s*)?(?:(\\d+)\\s*Min\\.?\\s*)?(?:(\\d+(?:[.,]\\d+)?)\\s*Sek\\.?\\s*)?$");
    private static final Pattern QUANTITY = Pattern.compile("^(" + AMOUNT + "(?:\\s*[-–]\\s*" + AMOUNT + ")?)\\s*(?:(kg|g|ml|l|TL|EL|Stück|Prisen?|Messerspitzen?|Päckchen|Dosen?)\\b\\s*)?(.*)$");

    public static class Document {
        public String version;
        public boolean edited;
        public boolean sourceChanged;
        public String name;
        public String recipeYield;
        public List<Section> sections = new ArrayList<>();
        public List<String> warnings = new ArrayList<>();
        public RecipeDefinition preview;
    }
    public static class Section {
        public String name;
        public List<Ingredient> ingredients = new ArrayList<>();
        public List<Step> steps = new ArrayList<>();
    }
    public static class Ingredient { public String amount = ""; public String unit = ""; public String name = ""; }
    public static class Step { public List<Part> parts = new ArrayList<>(); }
    public static class Part { public String text; public Command command; public String preserved; }
    public static class Command { public BigDecimal seconds; public BigDecimal speed; public String temperature = "off"; public boolean reverse; }

    public static String fingerprint(RecipeDefinition recipe) {
        try {
            byte[] data = JSON.writeValueAsBytes(recipe);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder result = new StringBuilder();
            String hex = "0123456789abcdef";
            for (byte value : hash) result.append(hex.charAt((value & 255) >>> 4)).append(hex.charAt(value & 15));
            return result.toString();
        } catch (Exception error) { throw new IllegalStateException("Rezept-Prüfsumme nicht verfügbar.", error); }
    }

    public static Document describe(RecipeDefinition recipe) {
        Document doc = new Document(); doc.name = recipe.getName(); doc.recipeYield = recipe.getRecipeYield(); doc.preview = recipe;
        if (recipe.getRecipeSections() != null) for (RecipeDefinition.RecipeSection source : recipe.getRecipeSections()) {
            Section section = new Section(); section.name = source.getName();
            if (source.getIngredients() != null) for (String line : source.getIngredients()) {
                Ingredient ingredient = new Ingredient(); ingredient.name = line;
                Matcher quantity = QUANTITY.matcher(line);
                if (quantity.matches() && !quantity.group(3).isBlank()) {
                    ingredient.amount = quantity.group(1); ingredient.unit = Optional.ofNullable(quantity.group(2)).orElse(""); ingredient.name = quantity.group(3);
                }
                section.ingredients.add(ingredient);
            }
            if (source.getInstructions() != null) for (String instruction : source.getInstructions()) {
                Step step = new Step(); String text = plain(instruction); Matcher matcher = BRACKETS.matcher(text); int start = 0;
                while (matcher.find()) {
                    if (matcher.start() > start) { Part part = new Part(); part.text = text.substring(start, matcher.start()); step.parts.add(part); }
                    Part part = new Part(); part.command = parse(matcher.group());
                    if (part.command == null) { part.preserved = matcher.group(); doc.warnings.add("Nicht unterstützter Originalbefehl bleibt unverändert: " + part.preserved); }
                    step.parts.add(part); start = matcher.end();
                }
                if (start < text.length() || step.parts.isEmpty()) { Part part = new Part(); part.text = text.substring(start); step.parts.add(part); }
                section.steps.add(step);
            }
            doc.sections.add(section);
        }
        return doc;
    }

    private static String plain(String value) {
        return Parser.unescapeEntities(value.replaceAll("(?i)<nobr>", "[").replaceAll("(?i)</nobr>", "]")
                .replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]*>", ""), false);
    }

    private static Command parse(String source) {
        try {
            Command value = new Command(); boolean duration = false, speed = false, temperature = false;
            for (String raw : source.substring(1, source.length() - 1).split("/", -1)) {
                String token = raw.trim(); Matcher time = TIME.matcher(token);
                if (time.matches() && !token.isEmpty()) {
                    if (duration) return null; duration = true;
                    value.seconds = new BigDecimal(Optional.ofNullable(time.group(1)).orElse("0")).multiply(new BigDecimal("3600"))
                            .add(new BigDecimal(Optional.ofNullable(time.group(2)).orElse("0")).multiply(new BigDecimal("60")))
                            .add(new BigDecimal(Optional.ofNullable(time.group(3)).orElse("0").replace(',', '.')));
                } else if (token.matches("(?i)Stufe\\s*[0-9]+(?:[.,][0-9]+)?") || token.equalsIgnoreCase("Sanftrührstufe")) {
                    if (speed) return null; speed = true;
                    value.speed = token.equalsIgnoreCase("Sanftrührstufe") ? new BigDecimal("0.3") : new BigDecimal(token.replaceFirst("(?i)Stufe\\s*", "").replace(',', '.'));
                } else if (token.equalsIgnoreCase("Linkslauf")) { if (value.reverse) return null; value.reverse = true;
                } else if (token.equalsIgnoreCase("Varoma") || token.matches("[0-9]+\\s*°\\s*C")) {
                    if (temperature) return null; temperature = true;
                    value.temperature = token.equalsIgnoreCase("Varoma") ? "Varoma" : token.replaceAll("[^0-9]", "");
                } else return null;
            }
            validate(value); return value;
        } catch (RuntimeException invalid) { return null; }
    }

    public static String commandText(Command value) {
        validate(value);
        BigDecimal[] minutes = value.seconds.divideAndRemainder(new BigDecimal("60"));
        List<String> tokens = new ArrayList<>(); String time = "";
        if (minutes[0].signum() > 0) time = minutes[0].stripTrailingZeros().toPlainString() + " Min.";
        if (minutes[1].signum() > 0 || time.isEmpty()) time += (time.isEmpty() ? "" : " ") + minutes[1].stripTrailingZeros().toPlainString() + " Sek.";
        tokens.add(time);
        if (!"off".equals(value.temperature)) tokens.add("Varoma".equals(value.temperature) ? "Varoma" : value.temperature + "°C");
        if (value.reverse) tokens.add("Linkslauf");
        tokens.add("Stufe " + value.speed.stripTrailingZeros().toPlainString());
        return "[" + String.join("/", tokens) + "]";
    }

    private static void validate(Command value) {
        check(value != null && value.seconds != null && value.speed != null, "Zeit und Stufe sind erforderlich.");
        check(value.seconds.signum() > 0 && value.seconds.compareTo(new BigDecimal("5940")) <= 0 &&
                (value.seconds.stripTrailingZeros().scale() <= 0 || value.seconds.compareTo(new BigDecimal("0.5")) == 0), "Zeit: ganze Sekunden bis 99 Minuten (oder 0,5 Sekunden).");
        check(value.speed.compareTo(BigDecimal.ZERO) == 0 || value.speed.compareTo(new BigDecimal("0.3")) == 0 ||
                (value.speed.compareTo(new BigDecimal("0.5")) >= 0 && value.speed.compareTo(BigDecimal.TEN) <= 0 && value.speed.multiply(new BigDecimal("2")).stripTrailingZeros().scale() <= 0), "Ungültige TM5-Stufe.");
        check(value.temperature != null && (value.temperature.equals("off") || value.temperature.equals("Varoma") ||
                value.temperature.equals("37") || value.temperature.matches("(?:4[05]|5[05]|6[05]|7[05]|8[05]|9[05]|1[01][05]|120)")), "Ungültige TM5-Temperatur.");
    }

    public static RecipeDefinition compile(RecipeDefinition original, Document doc) {
        check(doc != null, "Rezeptdaten fehlen.");
        RecipeDefinition result = JSON.convertValue(original, RecipeDefinition.class);
        result.setName(text(doc.name, 250, true)); result.setRecipeYield(text(doc.recipeYield, 250, false));
        check(doc.sections != null && !doc.sections.isEmpty() && doc.sections.size() <= 100, "1 bis 100 Rezeptabschnitte sind erforderlich.");
        Map<String, Integer> preserved = new HashMap<>();
        for (Section section : describe(original).sections) for (Step step : section.steps) for (Part part : step.parts)
            if (part.preserved != null) preserved.merge(part.preserved, 1, Integer::sum);
        List<RecipeDefinition.RecipeSection> sections = new ArrayList<>(); int stepCount = 0;
        for (Section section : doc.sections) {
            check(section != null && section.ingredients != null && section.steps != null && section.ingredients.size() <= 500 && section.steps.size() <= 500, "Ungültiger Rezeptabschnitt.");
            RecipeDefinition.RecipeSection out = new RecipeDefinition.RecipeSection(); out.setName(text(section.name, 250, false));
            List<String> ingredients = new ArrayList<>();
            for (Ingredient ingredient : section.ingredients) {
                check(ingredient != null, "Zutat fehlt.");
                ingredients.add(Arrays.asList(text(ingredient.amount, 80, false), text(ingredient.unit, 80, false), text(ingredient.name, 1000, true)).stream()
                        .filter(s -> s != null && !s.isEmpty()).collect(Collectors.joining(" ")));
            }
            out.setIngredients(ingredients); List<String> instructions = new ArrayList<>();
            for (Step step : section.steps) {
                check(step != null && step.parts != null && !step.parts.isEmpty() && step.parts.size() <= 100, "Leerer oder zu großer Schritt.");
                StringBuilder line = new StringBuilder();
                for (Part part : step.parts) {
                    check(part != null, "Schrittinhalt fehlt.");
                    int kinds = (part.text == null ? 0 : 1) + (part.command == null ? 0 : 1) + (part.preserved == null ? 0 : 1);
                    check(kinds == 1, "Schrittinhalt ist nicht eindeutig.");
                    if (part.command != null) line.append(commandText(part.command));
                    else if (part.preserved != null) {
                        check(preserved.getOrDefault(part.preserved, 0) > 0, "Unbekannter Originalbefehl darf nicht verändert oder dupliziert werden.");
                        preserved.merge(part.preserved, -1, Integer::sum); line.append(part.preserved);
                    } else {
                        String value = text(part.text, 12000, false);
                        check(value == null || (!value.contains("[") && !value.contains("]")), "Gerätebefehle bitte über die Einstellungsfelder eingeben.");
                        line.append(Optional.ofNullable(value).orElse(""));
                    }
                }
                check(!line.toString().isBlank(), "Leerer Zubereitungsschritt."); instructions.add(line.toString()); stepCount++;
            }
            out.setInstructions(instructions); sections.add(out);
        }
        check(stepCount > 0 && stepCount <= 1000, "1 bis 1000 Schritte sind erforderlich."); result.setRecipeSections(sections); return result;
    }

    private static String text(String value, int max, boolean required) {
        check((!required || value != null && !value.isBlank()) && (value == null || value.length() <= max && !value.contains("<") && !value.contains(">") && value.indexOf(0) < 0), "Text fehlt, ist zu lang oder enthält HTML.");
        return value;
    }
    private static void check(boolean valid, String message) { if (!valid) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
