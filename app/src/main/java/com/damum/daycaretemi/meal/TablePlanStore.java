package com.damum.daycaretemi.meal;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 식탁 순회 설정 저장 (기기 안 SharedPreferences, 위치 이름·인원만). 배식 화면과 서버 배식 명령(DeliveryBridge)이 같이 쓴다.
 */
final class TablePlanStore {

    private static final String PREFS = "table_serving";
    private static final String KEY_PLAN = "plan";
    private static final String KEY_RETURN = "return_home";
    static final int DEFAULT_PER_TABLE = 4;

    private TablePlanStore() {}

    /** 저장된 식탁 순서·인원. 지금 temi에 있는 위치만 (이름은 temi 저장 이름 그대로 맞춤) */
    static LinkedHashMap<String, Integer> load(Context context, List<String> savedLocations) {
        LinkedHashMap<String, Integer> out = new LinkedHashMap<>();
        try {
            JSONArray arr = new JSONArray(prefs(context).getString(KEY_PLAN, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String saved = match(savedLocations, o.optString("loc"));
                if (saved != null) out.put(saved, o.optInt("n", DEFAULT_PER_TABLE));
            }
        } catch (JSONException e) {
            out.clear();
        }
        return out;
    }

    static boolean returnHome(Context context) {
        return prefs(context).getBoolean(KEY_RETURN, true);
    }

    static void save(Context context, Map<String, Integer> plan, boolean returnHome) {
        try {
            JSONArray arr = new JSONArray();
            for (Map.Entry<String, Integer> e : plan.entrySet())
                arr.put(new JSONObject().put("loc", e.getKey()).put("n", e.getValue()));
            prefs(context).edit().putString(KEY_PLAN, arr.toString()).putBoolean(KEY_RETURN, returnHome).apply();
        } catch (JSONException ignored) {
        }
    }

    /** 대소문자·앞뒤 공백 무시하고 temi 저장 이름을 찾는다. 없으면 null */
    static String match(List<String> savedLocations, String wanted) {
        if (wanted == null) return null;
        String w = wanted.trim().toLowerCase(Locale.ROOT);
        for (String s : savedLocations) if (s != null && s.trim().toLowerCase(Locale.ROOT).equals(w)) return s.trim();
        return null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
