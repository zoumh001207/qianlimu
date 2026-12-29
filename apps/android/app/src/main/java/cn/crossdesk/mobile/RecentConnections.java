package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** History and encrypted passwords are isolated by server; history never contains secrets. */
final class RecentConnections {
    private static final int RECENT_LIMIT = 20;
    private final SharedPreferences preferences;
    private final SecretStore secrets;
    private final Context context;
    RecentConnections(Context context){this.context=context.getApplicationContext();preferences=context.getSharedPreferences("settings",Context.MODE_PRIVATE);secrets=new SecretStore(context);}
    private String key(String server){return "recentList:"+server;}
    private String credential(String server,String id){return "remote-password:"+server+":"+id;}
    static String storageKey(String server, String id) {
        byte[] scope = new JSONArray().put(server).put(id).toString().getBytes(StandardCharsets.UTF_8);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(scope);
            StringBuilder key = new StringBuilder(64);
            for (byte b : hash) key.append(String.format(Locale.ROOT, "%02x", b & 255));
            return key.toString();
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
    SharedPreferences deviceProfile(String server, String id) {
        String key = storageKey(server.toLowerCase(Locale.ROOT), id);
        return context.getSharedPreferences("session-profile-" + key, Context.MODE_PRIVATE);
    }
    // 仅展示设备码记录。写入时合并旧版的其他记录，升级或降级不丢失本地数据。
    JSONArray list(String server) {
        JSONArray stored = storedRecords(server), devices = new JSONArray();
        for (int i = 0; i < stored.length(); i++) {
            JSONObject item = stored.optJSONObject(i);
            if (item != null && DeviceCode.valid(item.optString("id"))) devices.put(item);
        }
        return devices;
    }

    // 旧版记录没有连接时间，仍按原顺序展示。只有明确删除过的记录才从历史和首页推荐中隐去。
    static JSONArray historyRows(JSONArray devices) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < devices.length(); i++) {
            JSONObject device = devices.optJSONObject(i);
            if (device != null && !device.optBoolean("historyCleared")) rows.put(device);
        }
        return rows;
    }

    private String persisted(String server, JSONArray devices) {
        JSONArray original = storedRecords(server);
        JSONArray merged = new JSONArray();
        for (int i = 0; i < devices.length(); i++) merged.put(devices.opt(i));
        for (int i = 0; i < original.length(); i++) {
            JSONObject row = original.optJSONObject(i);
            if (row != null && !DeviceCode.valid(row.optString("id"))) merged.put(row);
        }
        return merged.toString();
    }

    private JSONArray storedRecords(String server){
        try {
            if(!preferences.contains(key(server))){
                String legacy=preferences.getString("recent:"+server,"");
                if(!legacy.isEmpty())return new JSONArray().put(new JSONObject().put("id",legacy).put("name",legacy));
            }
            return new JSONArray(preferences.getString(key(server),"[]"));
        }
        catch(org.json.JSONException error){return new JSONArray();}
    }
    boolean remembersPassword(String server,String id){
        JSONObject item = find(list(server), id);
        return item != null && item.optBoolean("remember");
    }
    private String boundCredential(String server,String id,String ref) {
        return credential(server,id)+":domain-v1:"+ref;
    }
    String password(String server,String id)throws Exception {
        return DeviceCode.valid(id) ? secrets.get(credential(server,id)) : "";
    }
    private void removeBound(String server,JSONObject item) {
        String ref=item.optString("credentialRef");
        if(!ref.isEmpty())secrets.remove(boundCredential(server,item.optString("id"),ref));
    }
    boolean contains(String server,String id){return find(list(server), id) != null;}
    String displayName(String server, String id) {
        JSONObject entry = find(list(server), id);
        return entry == null ? id : displayName(entry);
    }
    static String displayName(JSONObject item) {
        String alias = item.optString("alias");
        return alias.isEmpty() ? item.optString("name", item.optString("id")) : alias;
    }
    // 仅在本地搜索时忽略全半角、大小写和分隔空格，不改变连接或保存时的设备码校验。
    static String searchText(String text) {
        String value = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder compact = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) compact.append(c);
        }
        return compact.toString();
    }

    static boolean matchesSearch(JSONObject item, String query) {
        if (query.isEmpty()) return true;
        // 搜索可以使用桌面端复制来的分隔格式。只含连字符时不能匹配所有设备。
        String code = query.replace("-", "");
        if (!code.isEmpty() && item.optString("id").contains(code)
                || searchText(item.optString("alias")).contains(query)
                || searchText(item.optString("name")).contains(query)) return true;
        for (String group : groups(item)) {
            if (searchText(group).contains(query)) return true;
        }
        return false;
    }
    static Set<String> groups(JSONObject item) {
        Set<String> names = new TreeSet<>();
        JSONArray groups = item.optJSONArray("groups");
        if (groups == null) return names;
        for (int i = 0; i < groups.length(); i++) {
            String name = groups.optString(i).trim();
            if (!name.isEmpty()) names.add(name);
        }
        return names;
    }
    static Set<String> availableGroups(JSONArray records) {
        Set<String> names = new TreeSet<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject item = records.optJSONObject(i);
            if (item != null) names.addAll(groups(item));
        }
        return names;
    }
    private JSONObject find(JSONArray records, String id) {
        for (int i = 0; i < records.length(); i++) {
            JSONObject item = records.optJSONObject(i);
            if (item != null && id.equals(item.optString("id"))) return item;
        }
        return null;
    }
    boolean deleteGroup(String server, String name) {
        if (name.isEmpty()) return true;
        JSONArray records = list(server);
        boolean changed = false;
        for (int i = 0; i < records.length(); i++) {
            JSONObject item = records.optJSONObject(i);
            if (item == null) continue;
            JSONArray groups = item.optJSONArray("groups");
            if (groups == null) continue;
            for (int j = groups.length() - 1; j >= 0; j--) {
                if (name.equals(groups.optString(j).trim())) {
                    groups.remove(j);
                    changed = true;
                }
            }
        }
        return !changed || preferences.edit().putString(key(server), persisted(server, records)).commit();
    }

    // 收藏随设备保存在当前服务器的本地列表中。过期菜单不能重新创建已移除的设备。
    boolean setFavorite(String server, String id, boolean favorite) {
        JSONArray records = list(server);
        JSONObject item = find(records, id);
        if (item == null) return false;
        if (item.optBoolean("favorite") == favorite) return true;
        try {
            if (favorite) item.put("favorite", true);
            else item.remove("favorite");
        } catch (JSONException error) {
            return false;
        }
        return preferences.edit().putString(key(server), persisted(server, records)).commit();
    }

    void edit(String server, String id, String alias, Set<String> groups) {
        JSONArray records = list(server);
        JSONObject item = find(records, id);
        if (item == null) return;
        try {
            if (alias != null) item.put("alias", alias.trim());
            if (groups != null) item.put("groups", new JSONArray(groups));
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
        preferences.edit().putString(key(server), persisted(server, records)).apply();
    }
    // 只给原有的最近设备补充最后一次成功连接的时间，不另建连接日志。
    final class Visit {
        private final String server, id;
        private final long connectedAt = System.currentTimeMillis();
        private final long started = android.os.SystemClock.elapsedRealtime();
        private boolean finished;

        private Visit(String server, String id) {
            this.server = server;
            this.id = id;
        }

        void finish() {
            if (finished) return;
            finished = true;
            JSONArray records = list(server);
            JSONObject row = find(records, id);
            // 延迟到达的断开事件不能覆盖新连接，也不能把清空或删除过的记录写回来。
            if (row == null || row.optLong("connectedAt") != connectedAt) return;
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            try {
                row.put("connectedSeconds", Math.max(0L, elapsed / 1000L));
            } catch (JSONException ignored) { return; }
            preferences.edit().putString(key(server), persisted(server, records)).apply();
        }
    }

    boolean clearHistory(String server) {
        return clearHistory(server, null);
    }

    boolean deleteHistoryEntry(String server, String id) {
        return DeviceCode.valid(id) && clearHistory(server, id);
    }

    private boolean clearHistory(String server, String id) {
        JSONArray records = list(server);
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.optJSONObject(i);
            if (row == null || (id != null && !id.equals(row.optString("id")))) continue;
            row.remove("connectedAt");
            row.remove("connectedSeconds");
            try {
                row.put("historyCleared", true);
            } catch (JSONException ignored) { return false; }
        }
        // 设备信息、预览、分组和凭据仍由设备页维护。
        return preferences.edit().putString(key(server), persisted(server, records)).commit();
    }

    Visit save(String server,String id,String name,String platform,boolean remember,String password)throws Exception{
        if (!DeviceCode.valid(id)) throw new IllegalArgumentException("设备码无效");
        if(remember&&password.isEmpty())throw new IllegalArgumentException("访问密码不能为空");
        if(remember)secrets.put(credential(server,id),password);else secrets.remove(credential(server,id));
        JSONArray old = list(server);
        JSONObject item = find(old, id);
        if (item == null) item = new JSONObject().put("id", id).put("name", id);
        String oldRef=item.optString("credentialRef");
        item.remove("credentialRef");
        item.remove("spki");
        if (!name.isEmpty() && !name.equals(id)) item.put("name", name);
        Visit visit = new Visit(server, id);
        item.put("platform", platform).put("remember", remember).put("connectedAt", visit.connectedAt);
        item.remove("connectedSeconds");
        item.remove("historyCleared");
        JSONArray result = new JSONArray().put(item);
        // 保持原有最近 20 台的顺序。更早的收藏设备仍可访问，不随新连接清除它们的预览和设置。
        for (int i = 0; i < old.length(); i++) {
            JSONObject entry = old.optJSONObject(i);
            if (entry == null || id.equals(entry.optString("id"))) continue;
            if (result.length() < RECENT_LIMIT || entry.optBoolean("favorite")) result.put(entry);
        }
        if (!preferences.edit().putString(key(server), persisted(server, result)).commit()) {
            throw new IllegalStateException("Cannot save recent connection");
        }
        if (!oldRef.isEmpty()) secrets.remove(boundCredential(server, id, oldRef));
        for (int i = 0; i < old.length(); i++) {
            JSONObject dropped = old.optJSONObject(i);
            if (dropped != null && find(result, dropped.optString("id")) == null) {
                removeBound(server, dropped);
                RemotePreviewStore.get(context).remove(server, dropped.optString("id"));
            }
        }
        return visit;
    }
    void metadata(String server,String id,String name,String platform){
        JSONArray all=list(server);
        JSONObject item = find(all, id);
        if (item == null) return;
        try {
            if (!name.trim().isEmpty()) item.put("name", name.trim());
            item.put("platform", platform);
        } catch (JSONException ignored) { return; }
        preferences.edit().putString(key(server),persisted(server, all)).apply();
    }
    boolean removeDevice(String server, String id) {
        JSONArray old = list(server);
        JSONObject removed = find(old, id);
        if (removed == null) return true;
        JSONArray result = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            JSONObject entry = old.optJSONObject(i);
            if (entry != null && !id.equals(entry.optString("id"))) result.put(entry);
        }
        if (!preferences.edit().putString(key(server), persisted(server, result)).commit()) return false;
        removeBound(server, removed);
        secrets.remove(credential(server, id));
        deviceProfile(server, id).edit().clear().apply();
        RemotePreviewStore.get(context).remove(server, id);
        return true;
    }
}
