package moe.pentyum.evernight.agent.media.tts;


import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.EnumSet;
import java.util.List;

/** 管理页保存的密钥优先于启动配置。公开接口只使用来源标识。 */
public final class VolcengineCredentials {
    private final Path file;
    private final String serverKey;
    private final boolean allowEmpty;

    public VolcengineCredentials(TtsConfig video, String serverKey) {
        this(Path.of(video.outputDir(), ".credentials", "volcengine.key"), serverKey, false);
    }

    VolcengineCredentials(Path file, String serverKey, boolean allowEmpty) {
        this.file = file;
        this.serverKey = serverKey == null ? "" : serverKey.strip();
        this.allowEmpty = allowEmpty;
    }

    private String savedRaw() {
        try {
            return Files.readString(file);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new TtsException(500, "无法读取火山引擎密钥文件，请检查视频服务的文件权限");
        }
    }

    public String source() {
        String raw = savedRaw();
        if (raw != null) {
            String stripped = raw.strip();
            if (stripped.isEmpty()) return allowEmpty ? "empty" : "none";
            return "saved";
        }
        return serverKey.isEmpty() ? "none" : "server";
    }

    public boolean configured() {
        return !"none".equals(source());
    }

    String active() {
        String raw = savedRaw();
        if (raw != null) {
            String stripped = raw.strip();
            if (stripped.isEmpty() && allowEmpty) return "";
            return checked(stripped);
        }
        return serverKey;
    }

    static String checked(String value) {
        String key = value == null ? "" : value.strip();
        if (key.isEmpty()) throw new TtsException(400, "请输入火山引擎 API Key");
        if (key.length() > 4096 || !key.chars().allMatch(c -> c >= 33 && c <= 126)) {
            throw new TtsException(400, "API Key 格式无效，请检查是否包含空格、换行或非英文字符");
        }
        return key;
    }

    static String checkedOptional(String value) {
        String key = value == null ? "" : value.strip();
        if (key.isEmpty()) return "";
        return checked(key);
    }

    void save(String key) throws IOException {
        writeKey(checked(key));
    }

    void saveOptional(String key) throws IOException {
        String clean = allowEmpty ? checkedOptional(key) : checked(key);
        writeKey(clean);
    }

    private void writeKey(String key) throws IOException {
        Path dir = Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(dir, ".volcengine-", ".tmp");
        try {
            // POSIX 临时文件默认仅创建者可读写。Windows 在写入密钥前收紧继承的 ACL。
            var acl = Files.getFileAttributeView(tmp, AclFileAttributeView.class);
            if (acl != null) {
                acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            }
            Files.writeString(tmp, key);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    void delete() throws IOException {
        Files.deleteIfExists(file);
    }
}
