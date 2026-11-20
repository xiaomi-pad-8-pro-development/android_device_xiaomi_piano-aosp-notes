package com.alxp.pianonotes;
import org.json.*;
import java.util.*;
public class InkDocumentCheck {
 static int checks;
 static void check(boolean yes) { checks++; if (!yes) throw new AssertionError(checks); }
 static void reject(String text) throws Exception {
  try { InkDocument.read(text); throw new AssertionError("Accepted: " + text); }
  catch (JSONException expected) { checks++; }
 }
 public static void main(String[] args) throws Exception {
  String legacy = "[{\"pts\":[{\"x\":10,\"y\":20,\"p\":0.5}],\"pen\":\"PENCIL\"}]";
  var old = InkDocument.read(legacy);
  check(old.size()==1);
  check(old.get(0).getJSONObject(0).getJSONArray("pts").getJSONObject(0).getDouble("p")==0.5);
  check(new JSONArray(InkDocument.write(old)).similar(new JSONArray(legacy)));
  check(InkDocument.read("[]").size()==1);
  var pages = new ArrayList<JSONArray>(old); pages.add(new JSONArray());
  var reopened = InkDocument.read(InkDocument.write(pages));
  check(reopened.size()==2);
  check(reopened.get(0).similar(new JSONArray(legacy)));
  check(reopened.get(1).length()==0);
  reject("null"); reject("[] trailing"); reject("{}");
  reject("{\"format\":\"alxp-ink\",\"version\":2,\"pages\":[[]]}");
  reject("{\"format\":\"alxp-ink\",\"version\":1,\"pages\":[]}");
  reject("{\"format\":\"alxp-ink\",\"version\":1,\"pages\":[{}]}");
  reject("{\"format\":\"alxp-ink\",\"version\":1.5,\"pages\":[[]]}");
  reject("{\"format\":\"alxp-ink\",\"version\":\"1\",\"pages\":[[]]}");
  try { InkDocument.write(Arrays.asList((JSONArray)null)); throw new AssertionError(); }
  catch (JSONException expected) { checks++; }
  JSONArray tooMany = new JSONArray(); for(int i=0;i<257;i++) tooMany.put(new JSONArray());
  reject(new JSONObject().put("format","alxp-ink").put("version",1).put("pages",tooMany).toString());
  var styled = InkDocument.decode(InkDocument.write(pages));
  styled.get(0).paper = 3;
  styled.get(0).bookmark = "Project sketch";
  Collections.swap(styled, 0, 1);
  String saved = InkDocument.encode(styled);
  var moved = InkDocument.decode(saved);
  check(moved.get(0).paper == InkDocument.DEFAULT_PAPER);
  check(moved.get(0).bookmark.isEmpty());
  check(moved.get(1).paper == 3);
  check(moved.get(1).bookmark.equals("Project sketch"));
  check(InkDocument.read(saved).get(1).similar(new JSONArray(legacy)));
  moved.remove(0);
  check(InkDocument.decode(InkDocument.encode(moved)).get(0).paper == 3);
  moved.get(0).paper = InkDocument.DEFAULT_PAPER;
  moved.get(0).bookmark = "";
  check(new JSONArray(InkDocument.encode(moved)).similar(new JSONArray(legacy)));
  var invalid = new JSONObject(saved);
  invalid.getJSONArray("pageSettings").remove(0);
  reject(invalid.toString());
  for (Object bad : new Object[]{-2, 4, 1.5, "1", JSONObject.NULL}) {
   invalid = new JSONObject(saved);
   invalid.getJSONArray("pageSettings").getJSONObject(0).put("paper", bad);
   reject(invalid.toString());
  }
  for (Object bad : new Object[]{false, JSONObject.NULL, "x".repeat(121)}) {
   invalid = new JSONObject(saved);
   invalid.getJSONArray("pageSettings").getJSONObject(0).put("bookmark", bad);
   reject(invalid.toString());
  }
  System.out.println(checks + " compatibility checks passed");
 }
}
