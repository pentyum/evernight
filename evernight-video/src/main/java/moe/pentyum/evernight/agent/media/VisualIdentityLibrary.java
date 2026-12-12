package moe.pentyum.evernight.agent.media;


import org.springframework.core.io.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import javax.imageio.ImageIO;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Packaged model portraits plus editable groups under the configured video output directory. */
public class VisualIdentityLibrary {
    public static final String DEFAULT = "default";
    private static final String BUILTIN = "static/visual_identity/web/default/";
    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9-]{0,47}");
    private static final Pattern DEEPSEEK_PRO = Pattern.compile("(^|[^a-z])pro([^a-z]|$)");
    private static final List<String> MODELS = discoverModels();
    private static final Properties ALIASES = aliases();

    private static Properties aliases() {
        var aliases = new Properties();
        try (var in = new ClassPathResource("evernight-video/portrait-aliases.properties").getInputStream()) {
            aliases.load(in);
            return aliases;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    private final Path root;
    private final List<String> supportedModels;

    public VisualIdentityLibrary(Path output) { this(output,List.of()); }

    /** Additional model slots accept uploads without requiring a packaged default portrait. */
    public VisualIdentityLibrary(Path output, Collection<String> additionalModels) {
        root = output.toAbsolutePath().normalize().resolve("visual-identities");
        var ids = new TreeSet<>(MODELS);
        for (String id : additionalModels) {
            if (!SLUG.matcher(id).matches()) throw new IllegalArgumentException("Invalid portrait model ID");
            ids.add(id);
        }
        supportedModels = List.copyOf(ids);
    }
    public static final class PortraitException extends RuntimeException {
        private final int status;
        public PortraitException(int status,String message){super(message);this.status=status;}
        public int status(){return status;}
    }
    public record Group(String id, String label, List<String> models) {}
    public record Catalog(List<String> models, List<Group> groups) {}
    private static List<String> discoverModels() {
        try {
            return Arrays.stream(new PathMatchingResourcePatternResolver().getResources("classpath*:"+BUILTIN+"*.webp"))
                    .map(Resource::getFilename).filter(Objects::nonNull).map(s -> s.substring(0,s.length()-5)).distinct().sorted().toList();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public static List<String> models() { return MODELS; }
    public static String group(String value) {
        if (value == null || value.isBlank()) return DEFAULT;
        if ("vertical".equals(value) || "keyframes".equals(value)) throw new PortraitException(400,"此 ID 已用于短片目录，请换一个组 ID");
        if (!SLUG.matcher(value).matches() || value.matches("con|prn|aux|nul|com[1-9]|lpt[1-9]"))
            throw new PortraitException(400,"形象组 ID 只能使用小写字母、数字和连字符");
        return value;
    }
    public static String groupOf(String ref) { return ref.contains(":") ? group(ref.substring(0,ref.indexOf(':'))) : DEFAULT; }
    public static String modelOf(String ref) { return ref.substring(ref.indexOf(':')+1); }
    public static String qualified(String group, String model) { return group(group)+":"+model; }
    public static String portraitModel(String vendor,String model) {
        if (vendor == null) return null;
        String name = switch (vendor) {
            case "meta" -> Objects.toString(model,"").toLowerCase(Locale.ROOT).contains("muse") ? "muse" : null;
            default -> ALIASES.getProperty(vendor, vendor);
        };
        if ("deepseek".equals(name)) {
            String id = Objects.toString(model,"").toLowerCase(Locale.ROOT);
            if (id.contains("flash")) return "deepseek-flash";
            if (DEEPSEEK_PRO.matcher(id).find()) return "deepseek-pro";
            return null;
        }
        return name!=null && MODELS.contains(name) ? name : null;
    }

    private Path directory(String id) {
        Path dir=root.resolve(group(id));
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(dir)) throw new PortraitException(400,"形象目录无效");
        return dir;
    }
    private Path imagePath(String id, String model) {
        if (!supportedModels.contains(model)) throw new PortraitException(400,"未知的模型立绘");
        Path path=directory(id).resolve(model+".png");
        if (Files.isSymbolicLink(path)) throw new PortraitException(400,"形象文件路径无效");
        return path;
    }
    private static boolean file(Path path) { return Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS); }
    public String resolve(String id,String model) {
        Path p=imagePath(id,model);
        return qualified(file(p) ? group(id) : DEFAULT, model);
    }
    public Resource image(String ref) {
        String actual=resolve(groupOf(ref),modelOf(ref));
        String model=modelOf(actual);
        Path p=imagePath(groupOf(actual),model);
        return file(p) ? new FileSystemResource(p) : new ClassPathResource(BUILTIN+model+".webp");
    }
    public Catalog catalog() throws IOException {
        if (Files.isSymbolicLink(root)) throw new PortraitException(400,"形象目录无效");
        var groups=new ArrayList<Group>();
        groups.add(new Group(DEFAULT,DEFAULT,supportedModels.stream()
                .filter(m -> MODELS.contains(m) || file(imagePath(DEFAULT,m))).toList()));
        if (Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)) try(var paths=Files.list(root)) {
            for (Path dir:paths.sorted().toList()) {
                String id=dir.getFileName().toString();
                if (DEFAULT.equals(id) || !SLUG.matcher(id).matches() || !Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) continue;
                Path label=dir.resolve("name.txt");
                groups.add(new Group(id,file(label)?Files.readString(label).strip():id,
                        supportedModels.stream().filter(m -> file(imagePath(id,m))).toList()));
            }
        }
        return new Catalog(supportedModels,List.copyOf(groups));
    }
    public synchronized void create(String id,String name) throws IOException {
        Path dir=directory(id);
        if (DEFAULT.equals(group(id)) || Files.exists(dir)) throw new PortraitException(409,"形象组已存在");
        if (name==null || name.isBlank() || name.length()>80) throw new PortraitException(400,"请填写组名（最多 80 字）");
        Files.createDirectories(root);
        Files.createDirectory(dir);
        try { Files.writeString(dir.resolve("name.txt"),name.strip(),StandardOpenOption.CREATE_NEW); }
        catch(IOException ex){ Files.deleteIfExists(dir.resolve("name.txt")); Files.deleteIfExists(dir); throw ex; }
    }
    public synchronized void upload(String id,String model,byte[] bytes) throws IOException {
        Path p=imagePath(id,model);
        if (!DEFAULT.equals(id) && !Files.isDirectory(p.getParent())) throw new PortraitException(404,"找不到形象组");
        if (bytes.length>8_000_000 || bytes.length<24 || !Arrays.equals(bytes,0,8,new byte[]{(byte)137,80,78,71,13,10,26,10},0,8))
            throw new PortraitException(400,"请上传 8 MB 以内的 PNG 立绘");
        var header=java.nio.ByteBuffer.wrap(bytes);
        int w=header.getInt(16),h=header.getInt(20);
        if (w<=0 || h<=0 || (long)w*h>20_000_000) throw new PortraitException(400,"立绘不能超过 2000 万像素");
        try (var in=new ByteArrayInputStream(bytes)) {
            if (ImageIO.read(in)==null) throw new IOException();
        } catch(IOException invalid) { throw new PortraitException(400,"PNG 图片无法解码"); }
        Files.createDirectories(p.getParent());
        Path tmp=Files.createTempFile(p.getParent(),".portrait-",".tmp");
        try { Files.write(tmp,bytes); Files.move(tmp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
        finally { Files.deleteIfExists(tmp); }
    }
    public synchronized void remove(String id,String model) throws IOException { Files.deleteIfExists(imagePath(id,model)); }
}
