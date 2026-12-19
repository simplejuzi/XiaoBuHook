package com.xiaobu.condition;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按「单条自动指令」缓存带「微信语音/视频来电」触发条件的指令 id，文件在小布私有目录
 * files/xb_wechat_ring.json。由保存 hook / reconcile 写入，模块 App 的通知监听服务
 * 通过广播同步「当前是否有任意指令带该触发条件」状态。
 */
public final class WeChatRingStore {

    private static final String FILE_NAME = "xb_wechat_ring.json";

    private final File file;
    private final Map<Integer, WeChatRingConfig> items = new ConcurrentHashMap<>();

    public WeChatRingStore(Context context) {
        File dir = (context != null) ? context.getFilesDir() : null;
        if (dir == null) {
            dir = new File("/data/data/" + HookEntry.TARGET_PKG + "/files");
        }
        this.file = new File(dir, FILE_NAME);
        reload();
    }

    public File getFile() {
        return file;
    }

    public synchronized void reload() {
        items.clear();
        String json = readAll(file);
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(json);
            JSONObject map = root.optJSONObject("items");
            if (map == null) return;
            Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    int id = Integer.parseInt(k);
                    JSONObject obj = map.optJSONObject(k);
                    if (obj != null) items.put(id, WeChatRingConfig.parse(obj.toString()));
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Throwable t) {
            Log.e(Config.TAG, "WeChatRingStore reload error", t);
        }
    }

    public synchronized WeChatRingConfig get(int id) {
        WeChatRingConfig c = items.get(id);
        return c == null ? new WeChatRingConfig() : c;
    }

    public synchronized boolean has(int id) {
        return items.containsKey(id);
    }

    public synchronized void put(int id, WeChatRingConfig cfg) {
        if (cfg == null) return;
        items.put(id, cfg);
    }

    public synchronized void remove(int id) {
        items.remove(id);
    }

    public synchronized Map<Integer, WeChatRingConfig> all() {
        return items;
    }

    public synchronized boolean save() {
        try {
            JSONObject root = new JSONObject();
            root.put("v", 1);
            JSONObject map = new JSONObject();
            for (Map.Entry<Integer, WeChatRingConfig> e : items.entrySet()) {
                WeChatRingConfig c = e.getValue();
                if (c == null || !c.hasContent()) continue;
                map.put(String.valueOf(e.getKey()), new JSONObject(c.toJson()));
            }
            root.put("items", map);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            Log.i(Config.TAG, "WeChatRingStore saved " + file.getAbsolutePath()
                    + " entries=" + map.length());
            return true;
        } catch (Throwable t) {
            Log.e(Config.TAG, "WeChatRingStore save error", t);
            return false;
        }
    }

    private static String readAll(File f) {
        try {
            if (!f.exists() || f.length() == 0) return null;
            try (FileInputStream fis = new FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                int n = fis.read(buf);
                if (n > 0) return new String(buf, 0, n, StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "WeChatRingStore read error", t);
        }
        return null;
    }
}
