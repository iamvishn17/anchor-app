package com.anchor.app.testutil

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** A small valid .anc package. */
internal fun testPackage(id: String, version: String, name: String, descriptor: JSONObject): ByteArray {
    val app = descriptor.put("runtime", "anchor.compose-schema.v1").put("app_id", id).toString().toByteArray()
    val manifest = JSONObject().put("format", 2).put("id", id).put("name", name).put("version", version).put("publisher", "Test")
        .put("platforms", JSONArray().put("windows").put("android"))
        .put("implementations", JSONObject().put("android", JSONObject().put("runtime", "anchor.compose-schema.v1").put("entry", "android/app.json")))
        .put("files", JSONArray().put(JSONObject().put("path", "android/app.json").put("sha256", sha256(app))))
    return ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray()); zip.closeEntry()
        zip.putNextEntry(ZipEntry("files/android/app.json")); zip.write(app); zip.closeEntry()
    } }.toByteArray()
}

internal val DOC_WRITER = JSONObject("""{"schema":3,"text":{"styles":{
  "Normal text":{"level":0,"points":11,"bold":false,"color":"","above_px":0,"below_px":8},"Title":{"level":0,"points":28,"bold":true,"color":"","above_px":0,"below_px":4},
  "Heading 1":{"level":1,"points":20,"bold":true,"color":"","above_px":20,"below_px":8}}},
  "templates":[{"id":"blank","label":"Blank","title":"Untitled document","html":""},{"id":"meeting","label":"Meeting notes","title":"Meeting notes","html":"<h2 style=\"margin-top:16px;margin-bottom:6px;line-height:115%;\"><span style=\"font-size:16pt;font-weight:700;\">People</span></h2>"}]}""")

/** A habits app made only with the app kit. The same text is the example in docs/ANCHOR-APP-KIT.md. */
internal val HABITS = JSONObject("""{"kit":1,"schema":1,
  "records":{
    "habit":{"label":"Habit","title":"{name}","fields":[
      {"id":"name","label":"Name","type":"text","required":true},{"id":"weekdays","label":"Days","type":"weekdays"}]},
    "check":{"label":"Tick","fields":[]},
    "workout":{"label":"Workout","title":"{exercise}","fields":[
      {"id":"exercise","label":"Exercise","type":"text","required":true},{"id":"day","label":"Day","type":"date","default":"today","required":true},
      {"id":"minutes","label":"Time","type":"number","unit":"min"},{"id":"kind","label":"Kind","type":"choice","options":["Strength","Cardio"]}]}},
  "screens":[
    {"id":"today","title":"Today","blocks":[{"type":"checklist","label":"Habits","items":"habit","log":"check"},{"type":"add","record":"habit"},
      {"type":"timer","label":"Attack mode","record":"workout","minutes":25,"field":"minutes"}]},
    {"id":"gym","title":"Gym","blocks":[{"type":"value","label":"Minutes this week","unit":"min","goal":150,"value":{"record":"workout","op":"sum","field":"minutes","days":7}},
      {"type":"bars","label":"Last 7 days","value":{"record":"workout","op":"sum","field":"minutes"}},{"type":"add","record":"workout"},
      {"type":"list","label":"Workouts","record":"workout","sort":"-day","subtitle":"{kind} · {minutes} min · {day}"}]}],
  "widgets":[{"id":"today","surface":"services","title":"Habits today","blocks":[{"type":"checklist","items":"habit","log":"check"}]}],
  "score":{"type":"checklist","items":"habit","log":"check"}}""")

internal val ATTACK = JSONObject("""{"kit":1,"schema":1,"records":{"power":{"label":"Power","fields":[{"id":"name","type":"text"}]},
  "task":{"label":"Task","title":"{name}","fields":[{"id":"name","label":"Task","type":"text","required":true},{"id":"power","label":"Power","type":"ref","of":"power","required":true},{"id":"weekdays","label":"Days","type":"weekdays"}]},"check":{"label":"Tick","fields":[]}},
  "screens":[{"id":"today","title":"Today","blocks":[{"type":"checklist","items":"task","log":"check"}]},{"id":"week","title":"Week","blocks":[{"type":"add","record":"task","label":"Add a task"},{"type":"list","label":"Tasks","record":"task","sort":"name"}]}],
  "widgets":[{"id":"today","surface":"services","title":"Today's tasks","blocks":[{"type":"checklist","items":"task","log":"check"}]}],"score":{"type":"checklist","items":"task","log":"check"}}""")

internal val GRID = JSONObject("""{"kit":1,"schema":1,"records":{"area":{"label":"Area","fields":[{"id":"name","type":"text"}]},
  "routine":{"label":"Repeating box","title":"{name}","fields":[{"id":"name","label":"What will you do?","type":"text"},{"id":"area","label":"Area","type":"ref","of":"area"},{"id":"weekdays","label":"Days","type":"weekdays"}]},
  "step":{"label":"One-time box","title":"{name}","fields":[{"id":"name","label":"What will you do?","type":"text"}]},"check":{"label":"Tick","fields":[]}},
  "screens":[{"id":"today","title":"Today","blocks":[{"type":"checklist","items":"routine","log":"check"}]},{"id":"boxes","title":"Boxes","blocks":[{"type":"list","label":"Repeating","record":"routine","sort":"name"}]}],
  "score":{"type":"checklist","items":"routine","log":"check"}}""")
