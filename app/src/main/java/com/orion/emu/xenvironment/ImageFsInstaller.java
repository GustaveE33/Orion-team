package com.orion.emu.xenvironment;

import android.content.Context;

import com.orion.emu.R;
import com.orion.emu.container.Container;
import com.orion.emu.container.ContainerManager;
import com.orion.emu.contents.AdrenotoolsManager;
import com.orion.emu.contents.BundledTurnip;
import com.orion.emu.core.FileUtils;
import com.orion.emu.core.OnExtractFileListener;
import com.orion.emu.core.Packs;
import com.orion.emu.core.TarCompressorUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public abstract class ImageFsInstaller {
    public static final byte LATEST_VERSION = 22;

    public interface Progress {
        void at(int percent);
    }

    /** Unpacked, the files are about this many percent larger than packed: only the progress depends on it. */
    private static final float UNPACKED = 100.0f / 22;

    private static void resetContainerImgVersions(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            container.putExtra("imgVersion", null);
            container.saveData();
        }
    }

    /**
     * Unpacks Orion's Linux files, Wine and the graphics drivers that come with it. The containers and what was
     * added later stay. Takes minutes; false when the files could not be unpacked.
     */
    public static boolean install(Context context, Progress progress) {
        ImageFs imageFs = ImageFs.find(context);
        File rootDir = imageFs.getRootDir();
        AdrenotoolsManager drivers = new AdrenotoolsManager(context);
        String[] versions = context.getResources().getStringArray(R.array.wine_entries);
        List<String> bundled = BundledTurnip.fitting(context);

        // a Wine that comes with the app is unpacked; one that was downloaded is not a part of the system and is added later
        List<String> withApp = new ArrayList<>();
        for (String version : versions) if (Packs.exists(context, version + ".tzst")) withApp.add(version);

        long packed = FileUtils.getSize(context, "imagefs.tzst");
        for (String version : withApp) packed += FileUtils.getSize(context, version + ".tzst");
        for (String driver : bundled) packed += Math.max(0, FileUtils.getSize(context, drivers.getAssetPath(driver)));
        final long expected = Math.max(1, (long)(packed * UNPACKED));
        final AtomicLong unpacked = new AtomicLong();
        OnExtractFileListener count = (file, size) -> {
            if (size > 0) progress.at((int)Math.min(99, unpacked.addAndGet(size) * 100 / expected));
            return file;
        };

        // nothing is wiped unless everything that is to be put back is here
        if (!Packs.exists(context, "imagefs.tzst")) return false;
        for (String driver : bundled) if (!Packs.exists(context, drivers.getAssetPath(driver))) return false;

        // a Wine that is already in the system stays: it is put aside while the system is replaced, and back after
        File kept = new File(rootDir.getParentFile(), "imagefs-keep");
        putBack(rootDir, kept);
        for (String version : versions) {
            File old = new File(rootDir, "opt/" + version);
            if (old.isDirectory() && !withApp.contains(version)) {
                kept.mkdirs();
                old.renameTo(new File(kept, version));
            }
        }
        clearRootDir(rootDir);
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, "imagefs.tzst", rootDir, count)) {
            putBack(rootDir, kept);
            return false;
        }
        putBack(rootDir, kept);
        for (String version : withApp) {
            File target = new File(rootDir, "/opt/" + version);
            target.mkdirs();
            if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, version + ".tzst", target, count)) return false;
        }
        for (String driver : bundled) drivers.extractDriverFromResources(driver, count);
        com.orion.emu.contents.OldPaths.fix(rootDir);

        imageFs.createImgVersionFile(LATEST_VERSION);
        resetContainerImgVersions(context);
        progress.at(100);
        return true;
    }

    /** Moves the Wine builds that were put aside back into the system, unless one is there already. */
    private static void putBack(File rootDir, File kept) {
        File[] aside = kept.listFiles();
        if (aside == null) return;
        File opt = new File(rootDir, "opt");
        opt.mkdirs();
        for (File build : aside) {
            File target = new File(opt, build.getName());
            if (target.exists()) FileUtils.delete(build);
            else build.renameTo(target);
        }
        kept.delete();
    }

    private static void clearRootDir(File rootDir) {
        if (rootDir.isDirectory()) {
            File[] files = rootDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory() && file.getName().equals("home")) continue;
                    FileUtils.delete(file);
                }
            }
        }
        else rootDir.mkdirs();
    }
}