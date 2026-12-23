package com.fedibeti.fedminal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val bg = Color(0xFF080D16)
private val panel = Color(0xFF101A2A)
private val blue = Color(0xFF36A3FF)
private val muted = Color(0xFF8B9BB0)
private const val OWNER = "FEDIBETI"
private val excluded = setOf("voidex", "the-zulfiqar-add-on")
private data class Project(val name:String,val fullName:String,val description:String,val url:String,val icon:String,val stars:Int)
private sealed class Lookup {
    data class Found(val project:Project):Lookup()
    data object Missing:Lookup()
    data class Error(val message:String):Lookup()
}

class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs=getSharedPreferences("fed_minal",MODE_PRIVATE)
        setContent {
            var projects by remember { mutableStateOf(readProjects(prefs.getString("projects","[]")!!)) }
            var command by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var lines by remember { mutableStateOf(listOf("FED-MINAL terminal ready.","Connected account: FEDIBETI","Type /help to see commands.")) }
            val scope=rememberCoroutineScope()
            fun save(list:List<Project>) { projects=list; prefs.edit().putString("projects",writeProjects(list)).apply() }
            fun log(cmd:String,msg:String) { lines=(lines+("> "+cmd)+msg).takeLast(100) }
            fun runCommand(raw:String) {
                val cmd=raw.trim()
                if(cmd.isBlank() || busy) return
                when {
                    cmd.equals("/help",true)->log(cmd,"Commands:\n/help\n/list apps\n/add app \"Repository-Name\"\n/remove app \"Repository-Name\"\n/info")
                    cmd.equals("/list apps",true)->log(cmd,if(projects.isEmpty()) "Catalogue empty. Try /add app \"Draxzix-Player\"." else projects.joinToString("\n"){it.fullName})
                    cmd.equals("/info",true)->log(cmd,"FED-MINAL 0.1.0 • GitHub project terminal\nDownloads are coming in a later milestone.")
                    cmd.startsWith("/add app ",true)->{
                        val repo=cmd.substringAfter("/add app ").trim().removeSurrounding("\"").removeSurrounding("'")
                        when {
                            repo.isBlank() || repo.contains("/") -> log(cmd,"Usage: /add app \"Repository-Name\"")
                            repo.lowercase() in excluded -> log(cmd,"That repository is excluded from FED-MINAL.")
                            projects.any{it.name.equals(repo,true)} -> log(cmd,"Already in your catalogue.")
                            else -> {
                                busy=true
                                log(cmd,"Searching GitHub for "+OWNER+"/"+repo+" ...")
                                scope.launch {
                                    when(val result=withContext(Dispatchers.IO){lookup(repo)}) {
                                        is Lookup.Found -> {
                                            if(projects.any{it.fullName.equals(result.project.fullName,true)}) lines=(lines+"Already in your catalogue.").takeLast(100)
                                            else { save(projects+result.project); lines=(lines+("Added "+result.project.fullName+" to your catalogue.")).takeLast(100) }
                                        }
                                        Lookup.Missing -> lines=(lines+("Repository not found under "+OWNER+". Check the spelling.")).takeLast(100)
                                        is Lookup.Error -> lines=(lines+("GitHub lookup failed: "+result.message)).takeLast(100)
                                    }
                                    busy=false
                                }
                            }
                        }
                    }
                    cmd.startsWith("/remove app ",true)->{
                        val name=cmd.substringAfter("/remove app ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val next=projects.filterNot{it.name.equals(name,true)||it.fullName.equals(name,true)}
                        if(next.size==projects.size) log(cmd,"Project not found in catalogue.") else {save(next);log(cmd,"Removed "+name+".")}
                    }
                    else->log(cmd,"Unknown command. Type /help.")
                }
            }
            MaterialTheme(colorScheme=darkColorScheme(primary=blue,background=bg,surface=panel,onSurface=Color.White)) {
                Column(Modifier.fillMaxSize().background(bg).padding(18.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                    Text("FED-MINAL",color=Color.White,fontSize=28.sp,fontFamily=FontFamily.Monospace)
                    Text("GITHUB PROJECT TERMINAL",color=blue,fontSize=11.sp,letterSpacing=2.sp)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("PROJECT CATALOGUE",color=muted,fontSize=11.sp)
                        Spacer(Modifier.weight(1f)); Text(projects.size.toString()+" ADDED",color=blue,fontSize=10.sp)
                    }
                    if(projects.isEmpty()) {
                        Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(14.dp)).padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text("No projects yet",color=Color.White,fontSize=17.sp)
                            Text("Add a repository using the terminal below.",color=muted,fontSize=12.sp)
                        }
                    } else LazyColumn(Modifier.heightIn(max=210.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(projects,key={it.fullName}) { p ->
                            Row(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(12.dp)).padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                                AsyncImage(model=p.icon,contentDescription=p.name+" icon",modifier=Modifier.size(42.dp).background(Color(0xFF1C2B40),CircleShape))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.name,color=Color.White,fontSize=14.sp)
                                    Text(p.description.ifBlank{p.fullName},color=muted,fontSize=11.sp,maxLines=2)
                                }
                                Text("★ "+p.stars,color=blue,fontSize=11.sp)
                            }
                        }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("TERMINAL",color=muted,fontSize=11.sp)
                        Spacer(Modifier.weight(1f))
                        if(busy) CircularProgressIndicator(Modifier.size(14.dp),color=blue,strokeWidth=2.dp)
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF050910),RoundedCornerShape(14.dp)).padding(14.dp)) {
                        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                            items(lines){line->Text(line,color=if(line.startsWith(">"))blue else Color(0xFFD2DCE8),fontSize=12.sp,fontFamily=FontFamily.Monospace,lineHeight=18.sp)}
                        }
                        HorizontalDivider(color=Color(0xFF23344A))
                        Row(Modifier.padding(top=9.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text("›",color=blue,fontSize=20.sp); Spacer(Modifier.width(8.dp))
                            BasicTextField(value=command,onValueChange={command=it},modifier=Modifier.weight(1f),singleLine=true,
                                textStyle=TextStyle(color=Color.White,fontSize=13.sp,fontFamily=FontFamily.Monospace),
                                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                                keyboardActions=KeyboardActions(onSend={runCommand(command);command=""}),
                                decorationBox={inner->if(command.isEmpty())Text("Enter command...",color=muted,fontSize=13.sp);inner()})
                            TextButton(onClick={runCommand(command);command=""},enabled=!busy){Text("RUN",color=blue)}
                        }
                    }
                    Text("GITHUB API CONNECTED • FEDIBETI",color=muted,fontSize=9.sp)
                }
            }
        }
    }
}

private fun lookup(repo:String):Lookup {
    var c:HttpURLConnection?=null
    return try {
        val name=java.net.URLEncoder.encode(repo,"UTF-8")
        c=(URL("https://api.github.com/repos/"+OWNER+"/"+name).openConnection() as HttpURLConnection).apply {
            requestMethod="GET";connectTimeout=12000;readTimeout=12000
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            setRequestProperty("User-Agent","FED-MINAL-Android")
        }
        when(c.responseCode) {
            200 -> {
                val j=JSONObject(c.inputStream.bufferedReader().use{it.readText()})
                val n=j.optString("name",repo)
                if(n.lowercase() in excluded) Lookup.Error("This repository is excluded.")
                else Lookup.Found(Project(n,j.optString("full_name"),j.optString("description"),j.optString("html_url"),j.optJSONObject("owner")?.optString("avatar_url","")?:"",j.optInt("stargazers_count")))
            }
            404 -> Lookup.Missing
            403,429 -> Lookup.Error("GitHub rate limit reached. Try again later.")
            else -> Lookup.Error("GitHub returned HTTP "+c.responseCode+".")
        }
    } catch(e:Exception) { Lookup.Error(e.message?:"Network unavailable.") } finally { c?.disconnect() }
}
private fun readProjects(raw:String):List<Project> = try {
    val a=JSONArray(raw)
    (0 until a.length()).mapNotNull{i->val j=a.optJSONObject(i)?:return@mapNotNull null
        Project(j.optString("name"),j.optString("fullName"),j.optString("description"),j.optString("url"),j.optString("icon"),j.optInt("stars"))}
} catch(_:Exception){emptyList()}
private fun writeProjects(list:List<Project>):String {
    val a=JSONArray()
    list.forEach{p->a.put(JSONObject().apply{put("name",p.name);put("fullName",p.fullName);put("description",p.description);put("url",p.url);put("icon",p.icon);put("stars",p.stars)})}
    return a.toString()
}