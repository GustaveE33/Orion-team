package com.orion.emu.contents;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;

import com.orion.emu.core.FileUtils;
import com.orion.emu.core.OnExtractFileListener;
import com.orion.emu.core.TarCompressorUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

public class ContentsManager {
    public static final String PROFILE_NAME = "profile.json";
    public static final String[] D7VK_TRUST_FILES = {"${system32}/ddraw.dll", "${syswow64}/ddraw.dll", "${system32}/d3dimm.dll", "${syswow64}/d3dimm.dll"};
    public static final String[] DXVK_TRUST_FILES = {"${system32}/d3d8.dll", "${system32}/d3d9.dll", "${system32}/d3d10.dll", "${system32}/d3d10_1.dll",
            "${system32}/d3d10core.dll", "${system32}/d3d11.dll", "${system32}/dxgi.dll", "${syswow64}/d3d8.dll", "${syswow64}/d3d9.dll", "${syswow64}/d3d10.dll",
            "${syswow64}/d3d10_1.dll", "${syswow64}/d3d10core.dll", "${syswow64}/d3d11.dll", "${syswow64}/dxgi.dll"};
    // DXML (DirectX 9, 10 and 11 for Mali): the DLLs it may replace (Direct3D 10 is d3d10core.dll alone; Wine's own d3d10.dll and d3d10_1.dll create their device through it)
    public static final String[] DXML_TRUST_FILES = {"${system32}/d3d9.dll", "${system32}/d3d10core.dll", "${system32}/d3d11.dll", "${system32}/dxgi.dll",
            "${syswow64}/d3d9.dll", "${syswow64}/d3d10core.dll", "${syswow64}/d3d11.dll", "${syswow64}/dxgi.dll"};
    public static final String[] VKD3D_TRUST_FILES = {"${system32}/d3d12core.dll", "${system32}/d3d12.dll",
            "${syswow64}/d3d12core.dll", "${syswow64}/d3d12.dll"};
    public static final String[] BOX64_TRUST_FILES = {"${bindir}/box64"};
    public static final String[] WOWBOX64_TRUST_FILES = {"${system32}/wowbox64.dll"};
    public static final String[] BOX64EC_TRUST_FILES = {
            "${system32}/libbox64ec.dll", "${system32}/box64ec.dll", "${system32}/box64.dll",
            "${system32}/libarm64ecbox64.dll", "${system32}/libarm64ecfex.dll", "${system32}/libwow64fex.dll",
            "${system32}/wowbox64.dll",
            "${libdir}/wine/aarch64-unix/libbox64ec.so", "${libdir}/wine/aarch64-unix/libarm64ecbox64.so",
            "${libdir}/wine/aarch64-unix/libarm64ecfex.so", "${libdir}/wine/aarch64-unix/libwow64fex.so"
    };
    public static final String[] FEXCORE_TRUST_FILES = {"${system32}/libwow64fex.dll", "${system32}/libarm64ecfex.dll", "${libdir}/wine/aarch64-unix/libwow64fex.so", "${libdir}/wine/aarch64-unix/libarm64ecfex.so"};
    private Map<String, String> dirTemplateMap;
    private Map<ContentProfile.ContentType, List<String>> trustedFilesMap;

    private SharedPreferences preferences;

    public enum InstallFailedReason {
        ERROR_NOSPACE,
        ERROR_BADTAR,
        ERROR_NOPROFILE,
        ERROR_BADPROFILE,
        ERROR_MISSINGFILES,
        ERROR_EXIST,
        ERROR_UNTRUSTPROFILE,
        ERROR_UNKNOWN
    }

    public enum ContentDirName {
        CONTENT_MAIN_DIR_NAME("contents"),
        CONTENT_WINE_DIR_NAME("wine"),
        CONTENT_DXVK_DIR_NAME("dxvk"),
        CONTENT_VKD3D_DIR_NAME("vkd3d"),
        CONTENT_BOX64_DIR_NAME("box64");

        private String name;

        ContentDirName(String name) {
            this.name = name;
        }

        @NonNull
        @Override
        public String toString() {
            return name;
        }
    }

    private final Context context;

    private HashMap<ContentProfile.ContentType, List<ContentProfile>> profilesMap;

    private ArrayList<ContentProfile> remoteProfiles;

    public ContentsManager(Context context) {
        this.context = context;
        this.preferences = context.getSharedPreferences("contents_manager_prefs", Context.MODE_PRIVATE);
    }

    // Method to mark the graphics driver as installed
    public void setGraphicsDriverInstalled(String driverVersion, boolean installed) {
        preferences.edit().putBoolean("graphics_driver_installed_" + driverVersion, installed).apply();
    }

    public interface OnInstallFinishedCallback {
        void onFailed(InstallFailedReason reason, Exception e);

        void onSucceed(ContentProfile profile);
    }

    public void setRemoteProfiles(String json) {
        remoteProfiles = RemoteList.read(json);
        syncContents();
    }

    public void syncContents() {
        profilesMap = new HashMap<>();

        // Ensure all content types are initialized in the profilesMap
        for (ContentProfile.ContentType type : ContentProfile.ContentType.values()) {
            profilesMap.put(type, new LinkedList<>());
        }

        for (ContentProfile.ContentType type : ContentProfile.ContentType.values()) {
            List<ContentProfile> profiles = profilesMap.get(type);


            // Load local profiles
            File typeFile = getContentTypeDir(context, type);
            File[] fileList = typeFile.listFiles();
            if (fileList != null) {
                for (File file : fileList) {
                    File proFile = new File(file, PROFILE_NAME);
                    if (proFile.exists() && proFile.isFile()) {
                        ContentProfile profile = readProfile(proFile);
                        if (profile != null) {
                            File source = new File(file, ContentProfile.SOURCE_FILE);
                            if (source.isFile()) profile.sourceUrl = FileUtils.readString(source).trim();
                            profiles.add(profile);
                            Log.d("ContentsManager", "Local profile loaded: " + profile.verName);
                        } else {
                            Log.w("ContentsManager", "Invalid local profile at: " + proFile.getAbsolutePath());
                        }
                    }
                }
            }

            // Add remote profiles for this type
            if (remoteProfiles != null) {
                for (ContentProfile remote : remoteProfiles) {
                    if (remote.type == type) {
                        boolean exists = false;
                        for (ContentProfile profile : profiles) {
                            if (profile.remoteUrl != null) continue;
                            // a downloaded package is known by its address; one added from a file by its name and number
                            if (profile.sourceUrl != null ? profile.sourceUrl.equals(remote.remoteUrl)
                                    : profile.verName.equalsIgnoreCase(remote.verName) && profile.verCode == remote.verCode) {
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            profiles.add(remote);
                            Log.d("ContentsManager", "Remote profile added: " + remote.verName);
                        }
                    }
                }
            }
        }
    }

    public void extraContentFile(Uri uri, OnInstallFinishedCallback callback) {
        extraContentFile(uri, getTmpDir(context), callback);
    }

    /** Unpacks into [file], so that several packages can wait or be installed at once. */
    public void extraContentFile(Uri uri, File file, OnInstallFinishedCallback callback) {
        FileUtils.delete(file);
        file.mkdirs();

        // a package may not write anywhere but into the folder it is unpacked in, by a path or through a link
        boolean[] escaped = {false};
        OnExtractFileListener inside = (target, size) -> {
            try {
                String root = file.getCanonicalPath(), path = target.getCanonicalPath();
                // a package packed as "." names the folder itself: it is there already, and nothing may take its place
                if (path.equals(root)) return null;
                if (path.startsWith(root + File.separator)) return target;
            } catch (IOException e) {
                Log.w("ContentsManager", "Unreadable path in a package", e);
            }
            escaped[0] = true;
            return null;
        };
        boolean ret;
        ret = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, context, uri, file, inside);
        if (!ret) {
            FileUtils.delete(file);
            file.mkdirs();
            ret = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, uri, file, inside);
        }
        if (escaped[0]) {
            FileUtils.delete(file);
            callback.onFailed(InstallFailedReason.ERROR_UNTRUSTPROFILE, null);
            return;
        }
        if (!ret) {
            callback.onFailed(InstallFailedReason.ERROR_BADTAR, null);
            return;
        }

        check(file, callback);
    }

    /** Reads the package unpacked in [file] and checks it can be installed. */
    public void check(File file, OnInstallFinishedCallback callback) {
        File proFile = new File(file, PROFILE_NAME);
        if (!proFile.exists()) {
            callback.onFailed(InstallFailedReason.ERROR_NOPROFILE, null);
            return;
        }

        ContentProfile profile = readProfile(proFile);
        if (profile == null) {
            callback.onFailed(InstallFailedReason.ERROR_BADPROFILE, null);
            return;
        }

        String imagefsPath = context.getFilesDir().getAbsolutePath() + "/imagefs";
        for (ContentProfile.ContentFile contentFile : profile.fileList) {
            File tmpFile = new File(file, contentFile.source);
            if (!tmpFile.exists() || !tmpFile.isFile() || !isSubPath(file.getAbsolutePath(), tmpFile.getAbsolutePath())) {
                callback.onFailed(InstallFailedReason.ERROR_MISSINGFILES, null);
                return;
            }

            String realPath = getPathFromTemplate(contentFile.target);
            if (!isSubPath(imagefsPath, realPath) || isSubPath(ContentsManager.getContentDir(context).getAbsolutePath(), realPath) || realPath.contains("dosdevices")) {
                callback.onFailed(InstallFailedReason.ERROR_UNTRUSTPROFILE, null);
                return;
            }
        }

        if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_WINE || profile.type == ContentProfile.ContentType.CONTENT_TYPE_PROTON) {
            File bin = new File(file, profile.wineBinPath);
            File lib = new File(file, profile.wineLibPath);
            File cp = new File(file, profile.winePrefixPack);

            if (!isSubPath(file.getAbsolutePath(), bin.getAbsolutePath()) || !isSubPath(file.getAbsolutePath(), lib.getAbsolutePath()) || !isSubPath(file.getAbsolutePath(), cp.getAbsolutePath())) {
                callback.onFailed(InstallFailedReason.ERROR_UNTRUSTPROFILE, null);
                return;
            }
            if (!bin.exists() || !bin.isDirectory() || !lib.exists() || !lib.isDirectory() || !cp.exists() || !cp.isFile()) {
                callback.onFailed(InstallFailedReason.ERROR_MISSINGFILES, null);
                return;
            }
        }

        callback.onSucceed(profile);
    }

    public void finishInstallContent(ContentProfile profile, OnInstallFinishedCallback callback) {
        finishInstallContent(profile, getTmpDir(context), callback);
    }

    public synchronized void finishInstallContent(ContentProfile profile, File unpacked, OnInstallFinishedCallback callback) {
        File installPath = getInstallDir(context, profile);
        if (installPath.exists()) {
            // lists carry different builds under one name: a downloaded one takes the next free number
            File source = new File(installPath, ContentProfile.SOURCE_FILE);
            boolean another = profile.sourceUrl != null && !(source.isFile() && profile.sourceUrl.equals(FileUtils.readString(source).trim()));
            while (another && installPath.exists()) {
                profile.verCode++;
                installPath = getInstallDir(context, profile);
            }
            if (!another || !renumber(new File(unpacked, PROFILE_NAME), profile.verCode)) {
                callback.onFailed(InstallFailedReason.ERROR_EXIST, null);
                return;
            }
        }
        if (profile.sourceUrl != null) FileUtils.writeString(new File(unpacked, ContentProfile.SOURCE_FILE), profile.sourceUrl);

        if (!installPath.mkdirs()) {
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, null);
            return;
        }

        if (!unpacked.renameTo(installPath)) {
            installPath.delete();
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, null);
            return;
        }

        callback.onSucceed(profile);
    }

    private static boolean renumber(File profile, int verCode) {
        try {
            JSONObject json = new JSONObject(FileUtils.readString(profile));
            json.put(ContentProfile.MARK_VERSION_CODE, verCode);
            return FileUtils.writeString(profile, json.toString(2));
        } catch (JSONException e) {
            return false;
        }
    }

    public ContentProfile readProfile(File file) {
        try {
            ContentProfile profile = new ContentProfile();
            JSONObject profileJSONObject = new JSONObject(FileUtils.readString(file));
            String typeName = profileJSONObject.getString(ContentProfile.MARK_TYPE);
            String verName = profileJSONObject.getString(ContentProfile.MARK_VERSION_NAME);
            // packages in the wild leave these out
            int verCode = profileJSONObject.optInt(ContentProfile.MARK_VERSION_CODE, 0);
            String desc = profileJSONObject.optString(ContentProfile.MARK_DESC, "");
            boolean wine = typeName.equalsIgnoreCase(ContentProfile.ContentType.CONTENT_TYPE_WINE.toString()) || typeName.equalsIgnoreCase(ContentProfile.ContentType.CONTENT_TYPE_PROTON.toString());

            // a Wine is a whole tree and need not list files
            JSONArray fileJSONArray = wine && !profileJSONObject.has(ContentProfile.MARK_FILE_LIST) ? new JSONArray() : profileJSONObject.getJSONArray(ContentProfile.MARK_FILE_LIST);
            List<ContentProfile.ContentFile> fileList = new ArrayList<>();
            for (int i = 0; i < fileJSONArray.length(); i++) {
                JSONObject contentFileJSONObject = fileJSONArray.getJSONObject(i);
                ContentProfile.ContentFile contentFile = new ContentProfile.ContentFile();
                contentFile.source = contentFileJSONObject.getString(ContentProfile.MARK_FILE_SOURCE);
                contentFile.target = contentFileJSONObject.getString(ContentProfile.MARK_FILE_TARGET);
                fileList.add(contentFile);
            }
            if (wine) {
                // the path of a Wine goes into command lines and search paths, which these would cut apart
                verName = verName.replaceAll("[\\s:;\"']+", "-");
                JSONObject wineJSONObject = profileJSONObject.getJSONObject(ContentProfile.MARK_WINE);
                profile.wineLibPath = wineJSONObject.getString(ContentProfile.MARK_WINE_LIBPATH);
                profile.wineBinPath = wineJSONObject.getString(ContentProfile.MARK_WINE_BINPATH);
                profile.winePrefixPack = wineJSONObject.getString(ContentProfile.MARK_WINE_PREFIX_PACK);
            }

            profile.type = ContentProfile.ContentType.getTypeByName(typeName);
            // the name becomes part of the folder the package is installed in
            if (profile.type == null || verName.isEmpty() || verName.contains("/") || verName.contains("\\") || verName.contains(".."))
                return null;
            profile.verName = verName;
            profile.verCode = verCode;
            profile.desc = desc;
            profile.fileList = fileList;
            return profile;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The installed package a stored choice means: "name-number" as the settings store it, or the bare name that
     * older settings hold. Null for a version the app brings itself.
     */
    public ContentProfile find(ContentProfile.ContentType type, String value) {
        if (value == null || value.isEmpty()) return null;
        if (profilesMap == null) syncContents();
        for (ContentProfile profile : profilesMap.get(type))
            if (profile.remoteUrl == null && (profile.verName + "-" + profile.verCode).equalsIgnoreCase(value)) return profile;
        for (ContentProfile profile : profilesMap.get(type))
            if (profile.remoteUrl == null && bare(profile.verName).equalsIgnoreCase(bare(value))) return profile;
        return null;
    }

    private static String bare(String version) {
        return version.toLowerCase().replaceFirst("^(fexcore|fex)-", "");
    }

    public List<ContentProfile> getProfiles(ContentProfile.ContentType type) {
        if (profilesMap != null)
            return profilesMap.get(type);
        return null;
    }

    public static File getInstallDir(Context context, ContentProfile profile) {
        return new File(getContentTypeDir(context, profile.type), profile.verName + "-" + profile.verCode);
    }

    public static File getContentDir(Context context) {
        return new File(context.getFilesDir(), ContentDirName.CONTENT_MAIN_DIR_NAME.toString());
    }

    public static File getContentTypeDir(Context context, ContentProfile.ContentType type) {
        return new File(getContentDir(context), type.toString());
    }

    public static File getTmpDir(Context context) {
        return new File(context.getFilesDir(), "tmp/" + ContentDirName.CONTENT_MAIN_DIR_NAME);
    }

    public static File getSourceFile(Context context, ContentProfile profile, String path) {
        return new File(getInstallDir(context, profile), path);
    }

    public static void cleanTmpDir(Context context) {
        File file = getTmpDir(context);
        FileUtils.delete(file);
        file.mkdirs();
    }

    public List<ContentProfile.ContentFile> getUnTrustedContentFiles(ContentProfile profile) {
        createTrustedFilesMap();
        List<ContentProfile.ContentFile> files = new ArrayList<>();
        for (ContentProfile.ContentFile contentFile : profile.fileList) {
            if (!trustedFilesMap.get(profile.type).contains(
                    Paths.get(getPathFromTemplate(contentFile.target)).toAbsolutePath().normalize().toString()))
                files.add(contentFile);
        }
        return files;
    }

    private boolean isSubPath(String parent, String child) {
        return Paths.get(child).toAbsolutePath().normalize().startsWith(Paths.get(parent).toAbsolutePath().normalize());
    }

    private void createDirTemplateMap() {
        if (dirTemplateMap == null) {
            dirTemplateMap = new HashMap<>();
            String imagefsPath = context.getFilesDir().getAbsolutePath() + "/imagefs";
            String drivecPath = imagefsPath + "/home/xuser/.wine/drive_c";
            dirTemplateMap.put("${libdir}", imagefsPath + "/usr/lib");
            dirTemplateMap.put("${system32}", drivecPath + "/windows/system32");
            dirTemplateMap.put("${syswow64}", drivecPath + "/windows/syswow64");
            dirTemplateMap.put("${bindir}", imagefsPath + "/usr/bin");
            dirTemplateMap.put("${sharedir}", imagefsPath + "/usr/share");
        }
    }

    private void createTrustedFilesMap() {
        if (trustedFilesMap == null) {
            trustedFilesMap = new HashMap<>();
            for (ContentProfile.ContentType type : ContentProfile.ContentType.values()) {
                List<String> pathList = new ArrayList<>();
                trustedFilesMap.put(type, pathList);

                String[] paths = switch (type) {
                    case CONTENT_TYPE_DXVK -> DXVK_TRUST_FILES;
                    case CONTENT_TYPE_DXML -> DXML_TRUST_FILES;
                    case CONTENT_TYPE_VKD3D -> VKD3D_TRUST_FILES;
                    case CONTENT_TYPE_BOX64 -> BOX64_TRUST_FILES;
                    case CONTENT_TYPE_WOWBOX64 -> WOWBOX64_TRUST_FILES;
                    case CONTENT_TYPE_BOX64EC -> BOX64EC_TRUST_FILES;
                    case CONTENT_TYPE_FEXCORE -> FEXCORE_TRUST_FILES;
                    case CONTENT_TYPE_D7VK -> D7VK_TRUST_FILES;
                    default -> new String[0];
                };
                for (String path : paths)
                    pathList.add(Paths.get(getPathFromTemplate(path)).toAbsolutePath().normalize().toString());
            }
        }
    }

    private String getPathFromTemplate(String path) {
        createDirTemplateMap();
        String realPath = path;
        for (String key : dirTemplateMap.keySet()) {
            realPath = realPath.replace(key, dirTemplateMap.get(key));
        }
        return realPath;
    }

    public void removeContent(ContentProfile profile) {
        if (profilesMap.get(profile.type).contains(profile)) {
            FileUtils.delete(getInstallDir(context, profile));
            profilesMap.get(profile.type).remove(profile);
            syncContents();
        }
    }

    public static String getEntryName(ContentProfile profile) {
        return profile.type.toString() + '-' + profile.verName + '-' + profile.verCode;
    }

    public ContentProfile getProfileByEntryName(String entryName) {
        if (entryName == null) return null;
        if (profilesMap == null) syncContents();
        int firstDashIndex = entryName.indexOf('-');
        int lastDashIndex = entryName.lastIndexOf('-');

        try {
            String typeName = entryName.substring(0, firstDashIndex);
            String versionName = entryName.substring(firstDashIndex + 1, lastDashIndex);
            String versionCode = entryName.substring(lastDashIndex + 1);

            for (ContentProfile profile : profilesMap.get(ContentProfile.ContentType.getTypeByName(typeName))) {
                if (versionName.equals(profile.verName) && Integer.parseInt(versionCode) == profile.verCode)
                    return profile;
            }
        } catch (Exception e) {
        }

        return null;
    }

    public boolean applyContent(ContentProfile profile) {
        if (profile.type != ContentProfile.ContentType.CONTENT_TYPE_WINE || profile.type != ContentProfile.ContentType.CONTENT_TYPE_PROTON) {
            for (ContentProfile.ContentFile contentFile : profile.fileList) {
                File targetFile = new File(getPathFromTemplate(contentFile.target));
                File sourceFile = new File(getInstallDir(context, profile), contentFile.source);

                targetFile.delete();
                FileUtils.copy(sourceFile, targetFile);

                if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_BOX64 || targetFile.getName().endsWith(".so")) {
                    FileUtils.chmod(targetFile, 0771);
                }
            }
        } else {
            // TODO: do nothing?
        }
        return true;
    }

    /** Removes files previously copied into imagefs by [applyContent] for a non-Wine package. */
    public void removeAppliedContentFiles(ContentProfile profile) {
        if (profile == null || profile.fileList == null) return;
        if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_WINE || profile.type == ContentProfile.ContentType.CONTENT_TYPE_PROTON) return;
        for (ContentProfile.ContentFile contentFile : profile.fileList) {
            File targetFile = new File(getPathFromTemplate(contentFile.target));
            if (targetFile.exists()) targetFile.delete();
        }
    }
}
