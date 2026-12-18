package com.xiaobu.condition;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按「单条自动指令」存储执行条件。
 *
 * 配置完全在小布进程闭环：编辑页注入的 UI 写入，执行钩子读取。
 * 文件放在小布自己的私有目录 /data/data/com.coloros.shortcuts/files/，
 * 不受 scoped storage 影响，也不需要模块 App 参与。
 *
 * json 结构：
 * {
 *   "v": 1,
 *   "items": {
 *     "12": { <单条指令条件 Config.toJson()> },
 *     "35": { ... }
 *   }
 * }
 */
public final class ConditionStore {

    private static final String FILE_NAME = "xb_conditions.json";

    private final File file;
    private final Map<Integer, Config> items = new ConcurrentHashMap<>();
    private long lastLoaded = 0;
    private volatile Config template;

    public ConditionStore(Context context) {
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

    /** 从文件重新加载（文件很小，每次读一次，保证跨进程保存后立即可见）。 */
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
                    JSONObject condObj = map.optJSONObject(k);
                    if (condObj != null) {
                        items.put(id, Config.parse(condObj.toString()));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            JSONObject tpl = root.optJSONObject("template");
            if (tpl != null) {
                template = Config.parse(tpl.toString());
            } else {
                template = null;
            }
        } catch (Throwable t) {
            Log.e(Config.TAG, "ConditionStore reload error", t);
        }
    }

    /** 取某条指令的条件；不存在返回一个未启用的默认条件（=不拦截）。 */
    public synchronized Config get(int id) {
        Config c = items.get(id);
        if (c == null) {
            c = new Config(); // enabled=false
        }
        return c;
    }

    public synchronized boolean has(int id) {
        return items.containsKey(id);
    }

    public synchronized void put(int id, Config cond) {
        if (cond == null) return;
        items.put(id, cond);
    }

    public synchronized void remove(int id) {
        items.remove(id);
    }

    public synchronized Map<Integer, Config> all() {
        return items;
    }

    /** 写回文件。 */
    public synchronized boolean save() {
        try {
            JSONObject root = new JSONObject();
            root.put("v", 2);
            JSONObject map = new JSONObject();
            for (Map.Entry<Integer, Config> e : items.entrySet()) {
                Config c = e.getValue();
                // 注意：不能丢弃 enabled=false 的条件 —— 用户选了应用但还没开总开关时
                // 也必须持久化，否则返回重进就成空的了（只对完全无内容的占位不落盘）
                if (c == null || !c.hasContent()) continue;
                map.put(String.valueOf(e.getKey()), new JSONObject(c.toJson()));
            }
            root.put("items", map);
            if (template != null) {
                root.put("template", new JSONObject(template.toJson()));
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            // 先写临时文件再改名，避免写到一半被读到半截
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                // 某些实现 rename 到已存在文件会失败，退化为直接写
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            Log.i(Config.TAG, "ConditionStore saved " + file.getAbsolutePath() + " entries=" + map.length());
            return true;
        } catch (Throwable t) {
            Log.e(Config.TAG, "ConditionStore save error", t);
            return false;
        }
    }

    /** 「复制条件」暂存的一份模板（跨指令复用）。 */
    public synchronized void saveTemplate(Config c) {
        template = c == null ? null : c.copy();
    }

    public synchronized Config getTemplate() {
        return template == null ? null : template.copy();
    }

    public synchronized void clearTemplate() {
        template = null;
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
            Log.w(Config.TAG, "ConditionStore read error", t);
        }
        return null;
    }
}
