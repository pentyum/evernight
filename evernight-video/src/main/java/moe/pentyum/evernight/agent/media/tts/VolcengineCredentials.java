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

    public VolcengineCredentials(TtsConfig video, String serverKey) {
        this.file = Path.of(video.outputDir(), ".credentials", "volcengine.key");
        this.serverKey = serverKey.strip();
    }

    private String savedKey() {
        try {
            return checked(Files.readString(file));
        } catch (NoSuchFileException e) {
            return "";
        } catch (IOException e) {
            throw new TtsException(500, "无法读取火山引擎密钥文件，请检查视频服务的文件权限");
        }
    }

    public String source() {
        if (Files.isRegularFile(file)) return "saved";
        return serverKey.isEmpty() ? "none" : "server";
    }

    String active() {
        String saved = savedKey();
        return saved.isEmpty() ? serverKey : saved;
    }

    static String checked(String value) {
        String key = value == null ? "" : value.strip();
        if (key.isEmpty()) throw new TtsException(400, "请输入火山引擎 API Key");
        if (key.length() > 4096 || !key.chars().allMatch(c -> c >= 33 && c <= 126)) {
            throw new TtsException(400, "API Key 格式无效，请检查是否包含空格、换行或非英文字符");
        }
        return key;
    }

    void save(String key) throws IOException {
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
}
