package com.example.vault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

// Ограничивает доступ к каталогу и файлам хранилища.
public final class FilePermissions {

    private static final Logger LOGGER = Logger.getLogger(FilePermissions.class.getName());
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private FilePermissions() {
    }

    public static void restrictDirectory(Path path) {
        restrict(path, "rwx------", true);
    }

    public static void restrictFile(Path path) {
        restrict(path, "rw-------", false);
    }

    private static void restrict(Path path, String posixPermissions, boolean directory) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        if (WINDOWS) {
            restrictWindowsAcl(path, directory);
            return;
        }
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(posixPermissions));
        } catch (UnsupportedOperationException ignored) {
            // ФС без POSIX-атрибутов.
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Не удалось ограничить права доступа: " + path, e);
        }
    }

    private static void restrictWindowsAcl(Path path, boolean directory) {
        try {
            AclFileAttributeView view =
                    Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (view == null) {
                return;
            }
            UserPrincipal owner = Files.getOwner(path);
            if (owner == null) {
                return;
            }

            Set<AclEntryPermission> permissions = EnumSet.of(
                    AclEntryPermission.READ_DATA,
                    AclEntryPermission.WRITE_DATA,
                    AclEntryPermission.APPEND_DATA,
                    AclEntryPermission.READ_NAMED_ATTRS,
                    AclEntryPermission.WRITE_NAMED_ATTRS,
                    AclEntryPermission.EXECUTE,
                    AclEntryPermission.READ_ATTRIBUTES,
                    AclEntryPermission.WRITE_ATTRIBUTES,
                    AclEntryPermission.DELETE,
                    AclEntryPermission.READ_ACL,
                    AclEntryPermission.WRITE_ACL,
                    AclEntryPermission.WRITE_OWNER,
                    AclEntryPermission.SYNCHRONIZE);
            if (directory) {
                permissions.add(AclEntryPermission.LIST_DIRECTORY);
                permissions.add(AclEntryPermission.ADD_FILE);
                permissions.add(AclEntryPermission.ADD_SUBDIRECTORY);
                permissions.add(AclEntryPermission.DELETE_CHILD);
            }

            Set<AclEntryFlag> flags = directory
                    ? EnumSet.of(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT)
                    : EnumSet.noneOf(AclEntryFlag.class);

            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(permissions)
                    .setFlags(flags)
                    .build();
            view.setAcl(List.of(entry));
        } catch (IOException | SecurityException e) {
            LOGGER.log(Level.WARNING, "Не удалось ограничить Windows ACL: " + path, e);
        }
    }
}
