package com.orion.emu.contents;

import androidx.annotation.NonNull;

import java.util.List;

public class ContentProfile {
    public static final String MARK_TYPE = "type";
    public static final String MARK_VERSION_NAME = "versionName";
    public static final String MARK_VERSION_CODE = "versionCode";
    public static final String MARK_DESC = "description";
    public static final String MARK_FILE_LIST = "files";
    public static final String MARK_FILE_SOURCE = "source";
    public static final String MARK_FILE_TARGET = "target";
    public static final String MARK_WINE = "wine";
    public static final String MARK_WINE_BINPATH = "binPath";
    public static final String MARK_WINE_LIBPATH = "libPath";
    public static final String MARK_WINE_PREFIX_PACK = "prefixPack";
    /** Beside a package's profile: the address it was downloaded from. */
    public static final String SOURCE_FILE = "source.url";

    public enum ContentType {
        CONTENT_TYPE_WINE("Wine"),
        CONTENT_TYPE_PROTON("Proton"),
        CONTENT_TYPE_DXVK("DXVK"),
        CONTENT_TYPE_DXML("DXML"),
        CONTENT_TYPE_VKD3D("VKD3D"),
        CONTENT_TYPE_BOX64("Box64"),
        CONTENT_TYPE_WOWBOX64("WOWBox64"),
        CONTENT_TYPE_BOX64EC("Box64EC"),
        CONTENT_TYPE_FEXCORE("FEXCore"),
        CONTENT_TYPE_D7VK("D7VK");

        final String typeName;

        ContentType(String typeName) {
            this.typeName = typeName;
        }

        @NonNull
        @Override
        public String toString() {
            return typeName;
        }

        public static ContentType getTypeByName(String name) {
            for (ContentType type : ContentType.values())
                if (type.typeName.toLowerCase().equals(name.toLowerCase()))
                    return type;
            return null;
        }
    }

    public static class ContentFile {
        public String source;
        public String target;
    }

    public ContentType type;
    public String verName;
    public int verCode;
    public String desc;
    public List<ContentFile> fileList;
    public String wineLibPath;
    public String wineBinPath;
    public String winePrefixPack;
    /** Set on an entry of a download list; null on an installed package. */
    public String remoteUrl;
    /** Of an installed package: the address it came from, when it was downloaded. */
    public String sourceUrl;
    /** Of an entry of a download list: the Windows folder a Wine without its own is given. */
    public String prefixUrl;
    /** Tells apart two entries of a list that have one name. */
    public String variant;
    /** Of an entry of a download list that says what its file is: the file is checked against it. Null when not said. */
    public String sha256;
    public long size;
    /** Other addresses of the same file, tried when the first does not answer. */
    public List<String> alternates;
    /** The same for the Windows folder at [prefixUrl]. */
    public String prefixSha256;
    public long prefixSize;
    /** Of an entry of a download list: Orion's own pick, the one offered first when nothing is installed yet. */
    public boolean recommended;
    public List<String> prefixAlternates;
}
