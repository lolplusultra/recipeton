package com.recipeton.cookbook.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recipeton.cookbook.config.ApplicationConfiguration;
import com.recipeton.shared.domain.RecipeDefinition;
import com.recipeton.shared.util.ObjectMapperFactory;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.net.ssl.HttpsURLConnection;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Bounded public-page import. Never guesses automatic TM commands or activates USB. */
@Service
@RequiredArgsConstructor
public class RezeptweltImportService {
    public static final String BOOK = "Rezeptwelt_Import";
    private static final Set<String> PAGE_HOSTS = Set.of("www.rezeptwelt.de", "rezeptwelt.de");
    private static final Set<String> IMAGE_HOSTS = Set.of("www.rezeptwelt.de", "rezeptwelt.de", "d1a52lafkyga3q.cloudfront.net");
    private static final Pattern RECIPE_PATH = Pattern.compile("/[a-z0-9-]+-rezepte/[a-z0-9-]+/([a-z0-9]{4,12}(?:-[a-z0-9]{4,12}){4})/?");
    private static final Pattern DETAIL = Pattern.compile("window\\.recipeDetail\\s*=\\s*(\\{.*?\\})\\s*;?", Pattern.DOTALL);
    private static final String DOCUMENT_VERSION = "rezeptwelt-2";
    private final ApplicationConfiguration configuration;
    private final ObjectMapper json = new ObjectMapperFactory().createInstance(false);
    private final AtomicBoolean importing = new AtomicBoolean();

    public Map<String, Object> importRecipe(String url) throws IOException {
        URI uri = recipeUri(url);
        String id = identifier(uri);
        if (!importing.compareAndSet(false, true)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Ein Rezeptimport läuft bereits. Bitte kurz warten.");
        try {
            Path book = configuration.getDataRootPath().resolve(BOOK);
            Path summary = book.resolve(BOOK + ".json");
            List<CookbookService.RecipeSummary> rows = Files.isRegularFile(summary) ? json.readValue(summary.toFile(),
                    json.getTypeFactory().constructCollectionType(ArrayList.class, CookbookService.RecipeSummary.class)) : new ArrayList<>();
            if (rows.stream().anyMatch(r -> r.getUid().equals(id))) return result(id, true);
            byte[] html = download(uri, false, 4 * 1024 * 1024);
            Parsed parsed = parse(new String(html, StandardCharsets.UTF_8), uri);
            byte[] picture = download(parsed.image, true, 5 * 1024 * 1024);
            BufferedImage decoded = decodeImage(picture);
            // Nothing is indexed until the complete source/image/thumbnail have been written.
            Path sources = Files.createDirectories(book.resolve("recipe"));
            Path thumbnails = Files.createDirectories(book.resolve("export/material/photo/150x150"));
            Path archive = Files.createDirectories(book.resolve(".sources").resolve(id));
            atomicBytes(archive.resolve("source.html"), html);
            atomicJson(sources.resolve(id + ".yaml"), parsed.definition);
            atomicJpeg(sources.resolve(id + ".jpg"), decoded, 1200);
            atomicJpeg(thumbnails.resolve(id + ".jpg"), decoded, 150);
            CookbookService.RecipeSummary row = new CookbookService.RecipeSummary();
            row.setUid(id); row.setTitle(parsed.definition.getName()); row.setKeywords(parsed.definition.getKeywords());
            rows.add(row);
            atomicJson(summary, rows);
            Files.setLastModifiedTime(book, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
            return result(id, false);
        } finally { importing.set(false); }
    }

    private Map<String, Object> result(String id, boolean exists) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id); result.put("alreadyImported", exists);
        result.put("message", exists ? "Dieses Rezept ist bereits in der Bibliothek." : "Rezept importiert. Mit dem Hinzufügen zur TM5-Auswahl gilt es als von dir geprüft. Eindeutige Geräteangaben werden ohne KI übernommen.");
        return result;
    }

    static URI recipeUri(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value.trim());
            checkUri(uri, false);
            if (!RECIPE_PATH.matcher(uri.getPath()).matches()) throw new IllegalArgumentException();
            // Queries/fragments are tracking/navigation only, not part of recipe identity.
            return new URI("https", null, "www.rezeptwelt.de", -1, uri.getPath().replaceAll("/$", ""), null, null);
        } catch (Exception error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte einen vollständigen HTTPS-Rezeptlink von www.rezeptwelt.de eingeben.");
        }
    }

    static String identifier(URI uri) {
        try {
            String pathId = uri.getPath().substring(uri.getPath().lastIndexOf('/') + 1);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(pathId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("rw_");
            for (int i = 0; i < 12; i++) hex.append(String.format("%02x", digest[i]));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static void checkUri(URI uri, boolean image) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                !(image ? IMAGE_HOSTS : PAGE_HOSTS).contains(uri.getHost().toLowerCase(Locale.ROOT)) ||
                uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawPath().contains("%")) {
            throw new IllegalArgumentException("Adresse außerhalb der erlaubten Rezeptwelt-Quellen.");
        }
    }

    static void checkPublicAddress(InetAddress address) throws IOException {
        byte[] raw = address.getAddress();
        boolean privateV6 = raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
        boolean sharedV4 = raw.length == 4 && (raw[0] & 255) == 100 && (raw[1] & 255) >= 64 && (raw[1] & 255) <= 127;
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() ||
                address.isSiteLocalAddress() || address.isMulticastAddress() || privateV6 || sharedV4) throw new IOException("Nichtöffentliche Zieladresse blockiert.");
    }

    protected byte[] download(URI initial, boolean image, int maxBytes) throws IOException {
        URI uri = initial;
        long deadline = System.nanoTime() + Duration.ofSeconds(35).toNanos();
        for (int redirects = 0; redirects < 4; redirects++) {
            try { checkUri(uri, image); } catch (IllegalArgumentException error) { throw new IOException("Weiterleitung oder Bildadresse außerhalb von Rezeptwelt blockiert."); }
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) checkPublicAddress(address);
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8000); connection.setReadTimeout(12000);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; Recipeton-Rezeptimport/1.0)");
            connection.setRequestProperty("Accept", image ? "image/*" : "text/html");
            connection.setRequestProperty("Accept-Encoding", "identity");
            try {
                int code = connection.getResponseCode();
                if (code >= 300 && code <= 399) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Weiterleitung ohne Ziel.");
                    uri = uri.resolve(location); continue;
                }
                if (code != 200) throw new IOException("Rezeptwelt antwortet mit HTTP " + code + ". Keine Anmeldung oder Zugriffssperre wird umgangen.");
                if (connection.getContentLengthLong() > maxBytes) throw new IOException("Datei überschreitet das Importlimit.");
                try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192]; int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (System.nanoTime() > deadline || output.size() + read > maxBytes) throw new IOException("Downloadlimit oder Zeitlimit überschritten.");
                        output.write(buffer, 0, read);
                    }
                    return output.toByteArray();
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("Zu viele Weiterleitungen.");
    }

    static class Parsed { RecipeDefinition definition; URI image; }

    static Parsed parse(String html, URI source) throws IOException {
        Document document = Jsoup.parse(html, source.toString());
        Element root = document.selectFirst("[itemtype='https://schema.org/Recipe'], [itemtype='http://schema.org/Recipe']");
        if (root == null) throw new IOException("Keine vollständige Rezeptseite erkannt. Anmeldung/Zugriff oder Seitenformat prüfen.");
        String title = property(root, "name");
        List<RecipeDefinition.RecipeSection> sections = sections(root, false);
        long ingredients = sections.stream().mapToLong(s -> s.getIngredients().size()).sum();
        long steps = sections.stream().mapToLong(s -> s.getInstructions().size()).sum();
        if (title.isBlank() || title.length() > 300 || ingredients < 1 || ingredients > 500 || steps < 1 || steps > 200 ||
                sections.stream().flatMap(s -> s.getInstructions().stream()).anyMatch(s -> s.length() > 15000)) throw new IOException("Rezeptdaten unvollständig oder ungewöhnlich groß; nicht importiert.");
        String model = "unbekannt";
        for (Element script : document.select("script")) {
            Matcher detail = DETAIL.matcher(script.data());
            if (detail.find()) {
                try { model = new ObjectMapper().readTree(detail.group(1)).path("tm_version").asText("unbekannt"); }
                catch (IOException ignored) { /* Unknown model remains blocked for selection. */ }
            }
        }
        Element image = document.selectFirst("meta[property=og:image]");
        if (image == null) throw new IOException("Rezeptbild fehlt.");
        URI picture;
        try { picture = source.resolve(image.attr("content")); checkUri(picture, true); }
        catch (IllegalArgumentException error) { throw new IOException("Rezeptbild liegt nicht auf einer erlaubten Rezeptwelt-Bildquelle."); }
        List<String> hints = new ArrayList<>();
        hints.add("Rezeptwelt-Textrezept, Originalmodell: " + model + ". Nicht automatisch auf TM5-Kompatibilität geprüft.");
        hints.add("Eindeutige Geräteangaben werden ohne KI erkannt. Nicht erkannte Angaben manuell einstellen. Mit dem Hinzufügen zur TM5-Auswahl gilt das Rezept als vom Nutzer geprüft.");
        hints.add("Original: " + source);
        Element author = root.selectFirst("[itemprop=author]");
        Parsed result = new Parsed(); result.image = picture;
        result.definition = new RecipeDefinition().setName(title).setLocale("de-DE").setDevices(Collections.singletonList(model))
                .setSource(source.toString()).setAuthor(author == null ? "Rezeptwelt-Community" : property(author, "name"))
                .setRecipeYield(property(root, "recipeYield") + " Portion/en").setRecipeSections(sections).setHints(hints)
                .setRecipeCategory(Collections.singletonList("Rezeptwelt")).setKeywords(Collections.singletonList("Rezeptwelt"))
                .setDocumentVersion(DOCUMENT_VERSION);
        String total = property(root, "totalTime");
        try { if (!total.isBlank()) result.definition.setTotalTime(Duration.parse(total)); } catch (java.time.format.DateTimeParseException ignored) { }
        return result;
    }

    private static List<RecipeDefinition.RecipeSection> sections(Element root, boolean legacy) {
        List<RecipeDefinition.RecipeSection> sections = new ArrayList<>();
        // Keep ingredient groups separate, including quantities/preparation text.
        Set<Element> groups = new LinkedHashSet<>();
        for (Element ingredient : root.select("[itemprop=recipeIngredient]")) groups.add(ingredient.parent());
        for (Element group : groups) {
            List<String> ingredients = group.select("[itemprop=recipeIngredient]").stream().map(RezeptweltImportService::plain).collect(Collectors.toList());
            Element label = group.previousElementSibling();
            sections.add(new RecipeDefinition.RecipeSection().setName(label == null ? "Zutaten" : plain(label))
                    .setIngredients(ingredients).setInstructions(Collections.emptyList()));
        }
        for (Element section : root.select("[itemprop=recipeInstructions]")) {
            List<String> steps = section.select("[itemprop=text]").stream()
                    .map(e -> legacy ? plain(e) : instructionText(e)).filter(s -> !s.isBlank()).collect(Collectors.toList());
            if (steps.isEmpty() && section.selectFirst("[itemprop=itemListElement]") == null) {
                String text = legacy ? plain(section) : instructionText(section);
                if (!text.isBlank()) steps = Collections.singletonList(text);
            }
            String name = legacy ? legacyProperty(section, "name") : property(section, "name");
            if (!steps.isEmpty()) sections.add(new RecipeDefinition.RecipeSection().setName(name)
                    .setIngredients(Collections.emptyList()).setInstructions(steps));
        }
        return sections;
    }

    private static String property(Element root, String name) {
        for (Element element : root.select("[itemprop=" + name + "]")) {
            Element parent = element.parent();
            while (parent != null && parent != root && !parent.hasAttr("itemscope")) parent = parent.parent();
            if (parent == root) return element.hasAttr("content") ? element.attr("content").strip() : plain(element);
        }
        return "";
    }

    private static String legacyProperty(Element root, String name) {
        Element element = root.selectFirst("[itemprop=" + name + "]");
        return element == null ? "" : element.hasAttr("content") ? element.attr("content").strip() : plain(element);
    }

    /** Reinterpret untouched legacy imports from their local archive, without writes/network.
     * Custom edits, missing archives and other books always retain their stored definition. */
    public static RecipeDefinition restoreArchivedStructure(Path sourceFile, RecipeDefinition stored) throws IOException {
        Path recipeDirectory = sourceFile.toAbsolutePath().getParent();
        if (stored.getDocumentVersion() != null || recipeDirectory == null || recipeDirectory.getParent() == null ||
                !"recipe".equals(recipeDirectory.getFileName().toString()) || !BOOK.equals(recipeDirectory.getParent().getFileName().toString())) return stored;
        Path book = recipeDirectory.getParent();
        String id = sourceFile.getFileName().toString().replaceFirst("\\.yaml$", "");
        if (!id.matches("rw_[a-f0-9]{24}") || stored.getSource() == null) return stored;
        URI uri;
        try { uri = recipeUri(stored.getSource()); } catch (ResponseStatusException invalid) { return stored; }
        if (!identifier(uri).equals(id)) return stored;
        Path archive = book.resolve(".sources").resolve(id).resolve("source.html");
        if (!Files.isRegularFile(archive) || Files.isSymbolicLink(archive) ||
                !archive.toRealPath().startsWith(book.toRealPath()) || Files.size(archive) > 4 * 1024 * 1024) return stored;
        Element root = Jsoup.parse(Files.readString(archive), uri.toString())
                .selectFirst("[itemtype='https://schema.org/Recipe'], [itemtype='http://schema.org/Recipe']");
        if (root == null || !Objects.equals(stored.getName(), legacyProperty(root, "name")) ||
                !Objects.equals(stored.getRecipeSections(), sections(root, true))) return stored;
        RecipeDefinition corrected = new ObjectMapperFactory().createInstance(false).convertValue(stored, RecipeDefinition.class);
        corrected.setRecipeSections(sections(root, false)).setDocumentVersion(DOCUMENT_VERSION);
        return corrected;
    }

    private static String instructionText(Element element) {
        Element copy = element.clone();
        copy.select("script,style,iframe,object,.d-none,[hidden],[aria-hidden=true]").remove();
        for (Element icon : copy.select("img,svg")) {
            String text = icon.hasAttr("alt") ? icon.attr("alt") : icon.attr("title");
            icon.replaceWith(new TextNode(" " + (text.isBlank() ? "(Symbol im Original prüfen)" : text) + " "));
        }
        for (Element block : copy.select("p,div")) {
            if (block != copy) { block.before(new TextNode("\n\n")); block.after(new TextNode("\n\n")); }
        }
        for (Element line : copy.select("br")) line.replaceWith(new TextNode("\n"));
        return copy.wholeText().replace('[', '［').replace(']', '］').replace('\u00a0', ' ')
                .replaceAll("[\\t \\x0B\\f\\r]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n").strip();
    }

    static String plain(Element element) {
        Element copy = element.clone();
        copy.select("script,style,iframe,object").remove();
        for (Element icon : copy.select("img,svg")) {
            String text = icon.hasAttr("alt") ? icon.attr("alt") : icon.attr("title");
            icon.replaceWith(new TextNode(" " + (text.isBlank() ? "(Symbol im Original prüfen)" : text) + " "));
        }
        for (Element line : copy.select("br")) line.after(new TextNode(" "));
        // Brackets/nobr in downloaded text must never become executable Recipeton commands.
        return copy.text().replace('[', '［').replace(']', '］').replace('\u00a0', ' ').strip();
    }

    static BufferedImage decodeImage(byte[] bytes) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Rezeptbild ist keine unterstützte Bilddatei.");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > 40000000L) throw new IOException("Rezeptbild ist zu groß.");
                ImageReadParam param = reader.getDefaultReadParam();
                int sample = Math.max(1, (Math.max(width, height) + 1199) / 1200);
                param.setSourceSubsampling(sample, sample, 0, 0);
                return reader.read(0, param);
            } finally { reader.dispose(); }
        }
    }

    private void atomicJpeg(Path target, BufferedImage input, int max) throws IOException {
        double scale = Math.min(1, max / (double) Math.max(input.getWidth(), input.getHeight()));
        BufferedImage output = new BufferedImage(Math.max(1, (int) (input.getWidth() * scale)), Math.max(1, (int) (input.getHeight() * scale)), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = output.createGraphics();
        try { graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, output.getWidth(), output.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(input, 0, 0, output.getWidth(), output.getHeight(), null);
        } finally { graphics.dispose(); }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(output, "jpg", bytes)) throw new IOException("JPEG-Ausgabe nicht verfügbar.");
        atomicBytes(target, bytes.toByteArray());
    }

    private void atomicJson(Path target, Object value) throws IOException { atomicBytes(target, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(value)); }
    private void atomicBytes(Path target, byte[] value) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + ".part");
        Files.write(temporary, value);
        try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
    }
}
