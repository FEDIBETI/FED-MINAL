package com.fedibeti.fedminal

import android.app.DownloadManager
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

private val bg = Color(0xFF080D16)
private val panel = Color(0xFF101A2A)
private val blue = Color(0xFF36A3FF)
private val muted = Color(0xFF8B9BB0)
private const val OWNER = "FEDIBETI"
private const val REPOSITORY = "FED-MINAL"
private const val LARGE_DOWNLOAD_CONFIRM_BYTES = 1024L * 1024L * 1024L
private val excluded = setOf("voidex", "the-zulfiqar-add-on")

private data class Project(val name:String,val fullName:String,val description:String,val url:String,val icon:String,val stars:Int)
private data class Release(val tag:String,val title:String,val date:String,val notes:String,val url:String,val assets:List<ReleaseAsset>)
private data class ReleaseAsset(val name:String,val url:String,val size:Long,val downloads:Int,val digest:String="")
private data class DownloadRecord(val name:String,val id:Long,val status:String="Queued")
private data class PendingLargeDownload(val repository:String,val asset:ReleaseAsset)
private data class DownloadUi(val name:String,val repository:String,val total:Long,val downloaded:Long,val speed:Long,val etaSeconds:Long,val status:String)

private class DownloadControl {
    @Volatile var paused=false
    @Volatile var cancelled=false
    @Synchronized fun pause(){paused=true}
    @Synchronized fun resume(){paused=false;(this as java.lang.Object).notifyAll()}
    @Synchronized fun cancel(){cancelled=true;paused=false;(this as java.lang.Object).notifyAll()}
    @Synchronized fun awaitActive(){
        while(paused && !cancelled) (this as java.lang.Object).wait()
        if(cancelled) throw CancellationException("Download cancelled.")
    }
}
private object RustTerminal {
    val available:Boolean = runCatching {
        System.loadLibrary("fedminal_terminal_core")
        true
    }.getOrDefault(false)

    @JvmStatic external fun nativeParseCommand(input:String):String

    fun parse(input:String):JSONObject? = if(!available) null else runCatching {
        JSONObject(nativeParseCommand(input))
    }.getOrNull()
}
private sealed class ApiResult<out T> {
    data class Success<T>(val value:T):ApiResult<T>()
    data object Missing:ApiResult<Nothing>()
    data class Error(val message:String):ApiResult<Nothing>()
}

class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs=getSharedPreferences("fed_minal",MODE_PRIVATE)
        val securePrefs=EncryptedSharedPreferences.create(this,"fed_minal_secure",MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        // Partial transfers are intentionally not resumed after process death yet; remove stale private temp files.
        filesDir.listFiles()?.filter { it.isFile && it.name.startsWith("download-") && it.name.endsWith(".part") }?.forEach { runCatching { it.delete() } }
        val savedDownloads=readDownloads(prefs.getString("downloads","[]")!!)
        val interruptedCount=savedDownloads.count{it.status=="Queued"||it.status=="Downloading"}
        if(interruptedCount>0) {
            val recovered=savedDownloads.map{if(it.status=="Queued"||it.status=="Downloading") it.copy(status="Failed") else it}
            prefs.edit().putString("downloads",writeDownloads(recovered)).apply()
        }
        setContent {
            var projects by remember { mutableStateOf(readProjects(prefs.getString("projects","[]")!!)) }
            var command by remember { mutableStateOf("") }
            var downloadFolderUri by remember { mutableStateOf(prefs.getString("download_folder_uri",null)) }
            var sortMode by remember { mutableStateOf(prefs.getString("sort_mode","name") ?: "name") }
            var pendingRemoval by remember { mutableStateOf<String?>(null) }
            var pendingDownloadClear by remember { mutableStateOf<String?>(null) }
            var pendingLargeDownload by remember { mutableStateOf<PendingLargeDownload?>(null) }
            var downloadUi by remember { mutableStateOf<DownloadUi?>(null) }
            var activeDownloadControl by remember { mutableStateOf<DownloadControl?>(null) }
            var activeDownloadJob by remember { mutableStateOf<Job?>(null) }
            var pendingRestore by remember { mutableStateOf<List<Project>?>(null) }
            var pendingRestoreSkipped by remember { mutableStateOf(0) }
            val sortedProjects=when(sortMode) { "stars" -> projects.sortedWith(compareByDescending<Project>{it.stars}.thenBy{it.name.lowercase()}); "recent" -> projects; else -> projects.sortedBy{it.name.lowercase()} }
            var commandHistory by remember { mutableStateOf(readHistory(prefs.getString("command_history","[]")!!)) }
            var busy by remember { mutableStateOf(false) }
            var selectedProject by remember { mutableStateOf<Project?>(null) }
            var showSettings by remember { mutableStateOf(false) }
            var showAccount by remember { mutableStateOf(false) }
            var accountBaseUrl by remember { mutableStateOf(prefs.getString("account_api_url","") ?: "") }
            var accountUsername by remember { mutableStateOf("") }
            var accountPassword by remember { mutableStateOf("") }
            var accountConfirmPassword by remember { mutableStateOf("") }
            var accountToken by remember { mutableStateOf(securePrefs.getString("account_token","") ?: "") }
            var accountInfo by remember { mutableStateOf<JSONObject?>(null) }
            var accountMessage by remember { mutableStateOf("Configure the deployed backend URL to use online accounts.") }
            var accountBusy by remember { mutableStateOf(false) }
            var showCreatorDashboard by remember { mutableStateOf(false) }
            var staffDashboardTab by remember { mutableStateOf("OVERVIEW") }
            var creatorSearch by remember { mutableStateOf("") }
            var creatorReason by remember { mutableStateOf("") }
            var creatorUsers by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorReports by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorAppeals by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorAudit by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorNetworks by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorSessions by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorStaff by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorReleases by remember { mutableStateOf(listOf<JSONObject>()) }
            var creatorWorkflowRuns by remember { mutableStateOf(listOf<JSONObject>()) }
            var systemBackendStatus by remember { mutableStateOf("Not checked") }
            var systemDatabaseStatus by remember { mutableStateOf("Not checked") }
            var systemGitHubStatus by remember { mutableStateOf("Not checked") }
            var systemDiagnosticMessage by remember { mutableStateOf("Run diagnostics to check service connectivity.") }
            var systemDiagnosticCheckedAt by remember { mutableStateOf("") }
            var showNetworkConfirm by remember { mutableStateOf(false) }
            var networkTargetUser by remember { mutableStateOf<JSONObject?>(null) }
            var networkDurationHours by remember { mutableStateOf("24") }
            var creatorStats by remember { mutableStateOf<JSONObject?>(null) }
            var creatorMessage by remember { mutableStateOf("") }
            var showReportForm by remember { mutableStateOf(false) }
            var showAppealForm by remember { mutableStateOf(false) }
            var reportTargetUsername by remember { mutableStateOf("") }
            var reportCategory by remember { mutableStateOf("other") }
            var reportDescription by remember { mutableStateOf("") }
            var appealUsername by remember { mutableStateOf("") }
            var appealPassword by remember { mutableStateOf("") }
            var appealMessage by remember { mutableStateOf("") }
            var submissionMessage by remember { mutableStateOf("") }
            var projectReleaseText by remember { mutableStateOf("Release information has not been loaded yet.") }
            var loadingProjectReleases by remember { mutableStateOf(false) }
            var lines by remember { mutableStateOf(listOf("FED-MINAL terminal ready.","Connected account: FEDIBETI",if(RustTerminal.available) "Rust terminal parser: loaded." else "Rust native parser unavailable; Kotlin compatibility mode active.")+(if(interruptedCount>0) listOf(interruptedCount.toString()+" interrupted download record(s) marked Failed after restart. Check the selected folder for any incomplete file.") else emptyList())+listOf("Type /help to see commands.")) }
            val scope=rememberCoroutineScope()
            fun save(list:List<Project>) { projects=list; prefs.edit().putString("projects",writeProjects(list)).apply() }
            fun append(msg:String) { lines=(lines+msg).takeLast(120) }
            fun log(cmd:String,msg:String) { append("> "+cmd); append(msg) }
            val folderPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if(uri!=null) {
                    val permissionSaved=runCatching {
                        contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        true
                    }.getOrDefault(false)
                    if(permissionSaved) {
                        downloadFolderUri=uri.toString()
                        prefs.edit().putString("download_folder_uri",uri.toString()).apply()
                        append("Download folder saved. FED-MINAL can keep access for release assets after the app closes.")
                    } else append("Could not retain access to that folder. Choose another folder and try again.")
                } else append("Folder selection cancelled. Choose a folder before downloading.")
            }
            fun launchLookup(cmd:String, action:suspend ()->String) {
                busy=true
                append("> "+cmd)
                scope.launch {
                    try {
                        val message=withContext(Dispatchers.IO) {
                            try { action() }
                            catch(e:kotlinx.coroutines.CancellationException) { throw e }
                            catch(e:Exception) { "Request failed: "+(e.message?: "Network unavailable.") }
                        }
                        append(message)
                    } finally {
                        busy=false
                    }
                }
            }
            fun beginDownload(repository:String,asset:ReleaseAsset) {
                if(activeDownloadJob?.isActive==true) { append("A download is already active. Finish or cancel it first."); return }
                val control=DownloadControl()
                val id=System.currentTimeMillis()
                val partial=File(filesDir,"download-"+id+".part")
                activeDownloadControl=control
                downloadUi=DownloadUi(asset.name,repository,asset.size,0L,0L,0L,"Starting")
                val records=readDownloads(prefs.getString("downloads","[]")!!)
                prefs.edit().putString("downloads",writeDownloads((records+DownloadRecord(asset.name,id,"Queued")).takeLast(50))).apply()
                append("> Downloading "+asset.name+" from "+repository)
                activeDownloadJob=scope.launch {
                    updateDownloadRecord(prefs,id,"Downloading")
                    try {
                        val saved=withContext(Dispatchers.IO) {
                            downloadAssetToPartial(asset,partial,control) { downloaded,speed ->
                                val remaining=calculateEtaSeconds(asset.size,downloaded,speed)
                                scope.launch {
                                    // Ignore queued progress updates after this transfer has ended or been cancelled.
                                    if(activeDownloadControl===control && downloadUi?.status !in setOf("Cancelling","Cancelled","Completed","Failed")) {
                                        downloadUi=DownloadUi(asset.name,repository,asset.size,downloaded,speed,remaining,if(control.paused) "Paused" else "Downloading")
                                    }
                                }
                            }
                            if(control.cancelled) throw CancellationException("Download cancelled.")
                            copyVerifiedAssetToTree(this@MainActivity,Uri.parse(downloadFolderUri!!),asset,partial)
                        }
                        partial.delete()
                        updateDownloadRecord(prefs,id,"Completed")
                        downloadUi=downloadUi?.copy(downloaded=asset.size,status="Completed")
                        append("Download completed: "+asset.name+"; saved as "+saved)
                    } catch(e:CancellationException) {
                        partial.delete()
                        updateDownloadRecord(prefs,id,"Cancelled")
                        downloadUi=downloadUi?.copy(status="Cancelled")
                        append("Download cancelled. The incomplete file was removed.")
                    } catch(e:Exception) {
                        partial.delete()
                        updateDownloadRecord(prefs,id,"Failed")
                        downloadUi=downloadUi?.copy(status="Failed")
                        append("Download failed: "+(e.message?: "Could not save the file."))
                    } finally { activeDownloadControl=null;activeDownloadJob=null }
                }
            }
            fun startGitHubAuth(mode:String) {
                if(accountBusy) return
                if(accountBaseUrl.isBlank()) {
                    accountMessage="Save the deployed HTTPS backend URL before using GitHub sign-in."
                    return
                }
                accountBusy=true
                accountMessage="Starting secure GitHub sign-in..."
                scope.launch {
                    try {
                        val start=withContext(Dispatchers.IO) {
                            accountRequest(accountBaseUrl,"/auth/github/start?mode="+mode,"GET",token=if(mode=="link") accountToken else null)
                        }
                        val authorizationUrl=start.optString("authorizationUrl")
                        val flowId=start.optString("flowId")
                        val authUri=Uri.parse(authorizationUrl)
                        if(flowId.isBlank() || !authUri.scheme.equals("https",true) || !authUri.host.equals("github.com",true)) {
                            throw IllegalStateException("The backend returned an invalid GitHub authorization link.")
                        }
                        accountMessage="Approve FED-MINAL in GitHub, then return here."
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,authUri))
                        var completed:JSONObject?=null
                        var lastError:String?=null
                        for(attempt in 0 until 400) {
                            delay(1500)
                            try {
                                val poll=withContext(Dispatchers.IO) {
                                    accountRequest(accountBaseUrl,"/auth/github/poll","POST",JSONObject().put("flowId",flowId))
                                }
                                if(!poll.optBoolean("pending")) {
                                    completed=poll
                                    break
                                }
                            } catch(e:Exception) {
                                lastError=e.message ?: "GitHub sign-in check failed."
                                if(lastError?.contains("expired",true)==true || lastError?.contains("already completed",true)==true) throw e
                            }
                        }
                        val response=completed ?: throw IllegalStateException(lastError ?: "GitHub sign-in timed out. Please try again.")
                        val newToken=response.optString("token")
                        if(newToken.isBlank()) throw IllegalStateException("GitHub verification finished, but no FED-MINAL session was returned.")
                        accountToken=newToken
                        securePrefs.edit().putString("account_token",newToken).apply()
                        accountInfo=response.optJSONObject("user") ?: withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=newToken)}
                        accountMessage=if(mode=="link") "GitHub account linked successfully." else "Signed in with GitHub successfully."
                    } catch(e:Exception) {
                        accountMessage=e.message ?: "GitHub sign-in failed."
                    } finally {
                        accountBusy=false
                    }
                }
            }
            fun runCommand(raw:String) {
                val rawCommand=raw.trim()
                if(rawCommand.isBlank() || busy) return
                val safeCommandLabel=redactCredentialCommand(rawCommand) ?: rawCommand
                val rustResult=RustTerminal.parse(rawCommand)
                if(RustTerminal.available && rustResult==null) {
                    log(safeCommandLabel,"Rust terminal parser could not process this command. No action was taken.")
                    return
                }
                if(rustResult!=null && !rustResult.optBoolean("valid")) {
                    log(safeCommandLabel,rustResult.optString("error","Invalid command syntax."))
                    return
                }
                val parsedTokens=rustResult?.optJSONArray("tokens")
                val commandParts=parsedTokens?.let { array -> (0 until array.length()).map { array.optString(it) } }
                    ?: tokenizeTerminalCommand(rawCommand)
                if(commandParts==null || commandParts.isEmpty()) {
                    log("/command","Could not parse command arguments. Check your quotes and try again.")
                    return
                }
                val cmd=commandParts.joinToString(" ") { token ->
                    if(token.any { it.isWhitespace() || it=='"' }) {
                        "\""+token.replace("\\","\\\\").replace("\"","\\\"")+"\""
                    } else token
                }
                val sensitiveCredentialCommand=commandParts[0].equals("/register",true) ||
                    (commandParts[0].equals("/login",true) && commandParts.getOrNull(1)?.equals("github",true)!=true && commandParts.size>1)
                if(!sensitiveCredentialCommand && commandHistory.lastOrNull()!=cmd) {
                    commandHistory=(commandHistory+cmd).takeLast(50)
                    prefs.edit().putString("command_history",writeHistory(commandHistory)).apply()
                }
                when {
                    commandParts[0].equals("/register",true)->{
                        if(commandParts.size!=4) {
                            append("> /register [credentials hidden]")
                            append("Usage: /register <USERNAME> <PASS> <CONFIRMPASS>. Passwords must be 12–128 characters.")
                        } else if(accountBaseUrl.isBlank()) {
                            append("> /register [credentials hidden]")
                            append("Save the deployed HTTPS backend URL in Settings → Account first.")
                        } else if(commandParts[2].length !in 12..128 || commandParts[3].length !in 12..128 || commandParts[2]!=commandParts[3]) {
                            append("> /register [credentials hidden]")
                            append("Passwords must be 12–128 characters and both entries must match.")
                        } else if(accountBusy) {
                            append("> /register [credentials hidden]")
                            append("An account request is already running.")
                        } else {
                            append("> /register [credentials hidden]")
                            accountBusy=true
                            scope.launch {
                                try {
                                    val response=withContext(Dispatchers.IO) {
                                        accountRequest(accountBaseUrl,"/auth/register","POST",JSONObject().apply {
                                            registrationPayload(commandParts[1],commandParts[2],commandParts[3]).forEach { (key,value) -> put(key,value) }
                                        })
                                    }
                                    val token=response.optString("token")
                                    if(token.isBlank()) throw IllegalStateException("The server did not return a session.")
                                    accountToken=token
                                    securePrefs.edit().putString("account_token",token).apply()
                                    accountInfo=response.optJSONObject("user")
                                    accountUsername=commandParts[1]
                                    accountPassword=""
                                    accountConfirmPassword=""
                                    append("Account created and signed in as "+accountInfo?.optString("username").orEmpty()+".")
                                } catch(e:Exception) { append("Registration failed: "+(e.message ?: "Request failed.")) }
                                finally { accountBusy=false }
                            }
                        }
                    }
                    commandParts[0].equals("/login",true) && commandParts.getOrNull(1)?.equals("github",true)==true->{
                        if(commandParts.size!=2) append("Usage: /login github")
                        else {
                            append("> /login github")
                            startGitHubAuth("login")
                        }
                    }
                    commandParts[0].equals("/login",true)->{
                        if(commandParts.size!=3) {
                            append("> /login [credentials hidden]")
                            append("Usage: /login <USERNAME> <PASS>")
                        } else if(accountBaseUrl.isBlank()) {
                            append("> /login [credentials hidden]")
                            append("Save the deployed HTTPS backend URL in Settings → Account first.")
                        } else if(accountBusy) {
                            append("> /login [credentials hidden]")
                            append("An account request is already running.")
                        } else {
                            append("> /login [credentials hidden]")
                            accountBusy=true
                            scope.launch {
                                try {
                                    val response=withContext(Dispatchers.IO) {
                                        accountRequest(accountBaseUrl,"/auth/login","POST",JSONObject().put("username",commandParts[1]).put("password",commandParts[2]))
                                    }
                                    val token=response.optString("token")
                                    if(token.isBlank()) throw IllegalStateException("The server did not return a session.")
                                    accountToken=token
                                    securePrefs.edit().putString("account_token",token).apply()
                                    accountInfo=response.optJSONObject("user")
                                    accountUsername=commandParts[1]
                                    accountPassword=""
                                    accountConfirmPassword=""
                                    append("Signed in as "+accountInfo?.optString("username").orEmpty()+".")
                                } catch(e:Exception) { append("Login failed: "+(e.message ?: "Request failed.")) }
                                finally { accountBusy=false }
                            }
                        }
                    }
                    commandParts[0].equals("/logout",true) && commandParts.size==1->{
                        append("> /logout")
                        if(accountToken.isBlank()) append("No account is currently signed in.")
                        else if(accountBusy) append("An account request is already running.")
                        else {
                            accountBusy=true
                            scope.launch {
                                try { withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/auth/logout","POST",token=accountToken)} }
                                catch(_:Exception) { append("The server could not be reached; the local session was still cleared.") }
                                accountToken=""
                                accountInfo=null
                                securePrefs.edit().remove("account_token").apply()
                                append("Signed out on this device.")
                                accountBusy=false
                            }
                        }
                    }
                    commandParts[0].equals("/account",true) && commandParts.size==1->{
                        append("> /account")
                        if(accountToken.isBlank() || accountBaseUrl.isBlank()) {
                            showAccount=true
                            append("No signed-in account. Open the account panel to configure the backend or register.")
                        } else if(accountBusy) append("An account request is already running.")
                        else {
                            accountBusy=true
                            scope.launch {
                                try {
                                    accountInfo=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=accountToken)}
                                    showAccount=true
                                    append("Account: "+accountInfo?.optString("username")+" • role: "+accountInfo?.optString("role")+" • status: "+accountInfo?.optString("status"))
                                } catch(e:Exception) { append("Account lookup failed: "+(e.message ?: "Request failed.")) }
                                finally { accountBusy=false }
                            }
                        }
                    }
                    commandParts[0].equals("/link",true) && commandParts.getOrNull(1)?.equals("github",true)==true && commandParts.size==2->{
                        append("> /link github")
                        if(accountToken.isBlank()) append("Sign in to your FED-MINAL account before linking GitHub.")
                        else startGitHubAuth("link")
                    }
                    commandParts[0].equals("/unlink",true) && commandParts.getOrNull(1)?.equals("github",true)==true && commandParts.size==2->{
                        append("> /unlink github")
                        if(accountToken.isBlank() || accountBaseUrl.isBlank()) append("Sign in and configure the backend first.")
                        else if(accountBusy) append("An account request is already running.")
                        else {
                            accountBusy=true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/auth/github/unlink","POST",JSONObject(),accountToken)}
                                    accountInfo=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=accountToken)}
                                    append("GitHub account unlinked. Password login remains available.")
                                } catch(e:Exception) { append("Could not unlink GitHub: "+(e.message ?: "Request failed.")) }
                                finally { accountBusy=false }
                            }
                        }
                    }
                    cmd.equals("/settings",true)->{ showSettings=true; log(cmd,"Opening Settings. You can also use the SETTINGS button in the top bar.") }
                    cmd.equals("/creator",true)->{
                        if(accountToken.isBlank() || accountBaseUrl.isBlank()) log(cmd,"Sign in to your FED-MINAL account and configure the backend URL first.")
                        else {
                            accountBusy=true
                            scope.launch {
                                try {
                                    val account=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=accountToken)}
                                    accountInfo=account
                                    val role=account.optString("role")
                                    if(role in listOf("creator","admin","moderator")) {
                                        showAccount=true
                                        staffDashboardTab=if(role=="moderator") "REPORTS" else "OVERVIEW"
                                        showCreatorDashboard=true
                                        if(role!="moderator") {
                                            creatorStats=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/overview","GET",token=accountToken)}
                                            val audit=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/audit","GET",token=accountToken)}
                                            val auditArray=audit.optJSONArray("events")
                                            creatorAudit=if(auditArray==null) emptyList() else (0 until auditArray.length()).mapNotNull{auditArray.optJSONObject(it)}
                                        }
                                        if(role=="creator" || role=="admin") {
                                            val users=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/users","GET",token=accountToken)}
                                            val userArray=users.optJSONArray("users")
                                            creatorUsers=if(userArray==null) emptyList() else (0 until userArray.length()).mapNotNull{userArray.optJSONObject(it)}
                                        }
                                        val reports=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/reports?status=open","GET",token=accountToken)}
                                        val reportArray=reports.optJSONArray("reports")
                                        creatorReports=if(reportArray==null) emptyList() else (0 until reportArray.length()).mapNotNull{reportArray.optJSONObject(it)}
                                        if(role=="creator") {
                                            val appeals=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/appeals?status=open","GET",token=accountToken)}
                                            val appealArray=appeals.optJSONArray("appeals")
                                            creatorAppeals=if(appealArray==null) emptyList() else (0 until appealArray.length()).mapNotNull{appealArray.optJSONObject(it)}
                                            val networks=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/networks","GET",token=accountToken)}
                                            val networkArray=networks.optJSONArray("restrictions")
                                            creatorNetworks=if(networkArray==null) emptyList() else (0 until networkArray.length()).mapNotNull{networkArray.optJSONObject(it)}
                                            val sessions=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/sessions","GET",token=accountToken)}
                                            val sessionArray=sessions.optJSONArray("sessions")
                                            creatorSessions=if(sessionArray==null) emptyList() else (0 until sessionArray.length()).mapNotNull{sessionArray.optJSONObject(it)}
                                        }
                                        creatorMessage=role.uppercase()+" dashboard loaded."
                                    } else log(cmd,"This account does not have staff dashboard access.")
                                } catch(e:Exception) { log(cmd,e.message ?: "Could not open Creator dashboard.") }
                                finally { accountBusy=false }
                            }
                        }
                    }
                    cmd.equals("/help",true)->log(cmd,"Commands:\n/help\n/settings\n/register <USERNAME> <PASS> <CONFIRMPASS>\n/login <USERNAME> <PASS> or /login github\n/logout\n/account\n/link github\n/unlink github\n/list apps\n/search apps \"query\"\n/search repo \"Repository-Name\" [from \"Creator\"]\n/search repos \"query\" [from \"Creator\"]\n/search repos from \"Creator\"\n/search user \"Creator\"\n/profile info \"Creator\"\n/repo info \"Repository-Name\" from \"Creator\"\n/sort apps name|stars|recent\n/add app \"Repository-Name\"\n/add repo \"Repository-Name\" [from \"Creator\"] or /add repo \"Creator/Repository\"\n/open repo \"Repository-Name\"\n/open releases \"Repository-Name\"\n/project open \"Repository-Name\"\n/project info \"Repository-Name\"\n/project check \"Repository-Name\"\n/project refresh \"Repository-Name\"\n/remove app \"Repository-Name\"\n/versions [\"Repository-Name\" [from \"Creator\"]]\n/changelog [\"Repository-Name\" [from \"Creator\"]]\n/release assets \"latest\" from \"Creator/Repository\"\n/open release \"latest\" from \"Creator/Repository\"\n/copy release \"latest\" from \"Creator/Repository\"\n/download folder\n/download version \"latest\" from \"Creator/Repository\"\n/download asset \"filename.zip\" from \"Creator/Repository\" (latest release)\n/downloads\n/downloads clear completed|failed\n/downloads clear confirm\n/downloads clear cancel\n/history\n/clear history\n/copy project \"Repository-Name\"\n/copy history\n/stats\n/copy catalogue\n/backup catalogue\n/restore catalogue\n/restore confirm\n/restore cancel\n/clear terminal\n/connection\n/engine\n/info")
                    cmd.equals("/list apps",true)->log(cmd,if(sortedProjects.isEmpty()) "Catalogue empty. Try /add app \"Draxzix-Player\"." else sortedProjects.joinToString("\n"){it.fullName})
                    cmd.startsWith("/sort apps ",true)->{
                        val mode=cmd.substringAfter("/sort apps ").trim().lowercase()
                        if(mode !in setOf("name","stars","recent")) log(cmd,"Usage: /sort apps name|stars|recent")
                        else { sortMode=mode; prefs.edit().putString("sort_mode",mode).apply(); log(cmd,"Catalogue sorting set to "+mode+".") }
                    }
                    cmd.startsWith("/search apps ",true)->{
                        val query=cmd.substringAfter("/search apps ").trim().removeSurrounding("\"").removeSurrounding("'")
                        if(query.isBlank()) log(cmd,"Usage: /search apps \"query\"")
                        else {
                            val matches=projects.filter{it.name.contains(query,true)||it.fullName.contains(query,true)||it.description.contains(query,true)}
                            log(cmd,if(matches.isEmpty()) "No added projects match: "+query else "Matching projects:\n"+matches.joinToString("\n"){it.fullName+" — "+it.description.ifBlank{"No description"}})
                        }
                    }
                    cmd.startsWith("/profile info ",true)->{
                        val creator=cmd.substringAfter("/profile info ").trim().removeSurrounding("\"").removeSurrounding("'")
                        if(creator.isBlank()) log(cmd,"Usage: /profile info Creator")
                        else launchLookup(cmd) {
                            val raw=apiGet("/users/"+java.net.URLEncoder.encode(creator,"UTF-8"))
                                ?: throw IllegalStateException("GitHub profile was not found.")
                            val user=JSONObject(raw)
                            "GitHub profile: "+user.optString("login")+"\nName: "+user.optString("name").ifBlank{"Not provided"}+"\nBio: "+user.optString("bio").ifBlank{"Not provided"}+"\nPublic repositories: "+user.optInt("public_repos")+"\nFollowers: "+user.optInt("followers")+"\nProfile: "+user.optString("html_url")
                        }
                    }
                    cmd.startsWith("/repo info ",true)->{
                        val target=cmd.substringAfter("/repo info ").trim()
                        val fullName=resolveRepositoryTarget(target,projects)
                        if(fullName==null) log(cmd,"Invalid repository reference. Use Repository from Creator or Creator/Repository.")
                        else launchLookup(cmd) {
                            val raw=apiGet("/repos/"+fullName) ?: throw IllegalStateException("Public repository was not found: "+fullName)
                            val repo=JSONObject(raw)
                            "Repository: "+repo.optString("full_name")+"\nDescription: "+repo.optString("description").ifBlank{"Not provided"}+"\nDefault branch: "+repo.optString("default_branch")+"\nStars: "+repo.optInt("stargazers_count")+"\nForks: "+repo.optInt("forks_count")+"\nOpen issues: "+repo.optInt("open_issues_count")+"\nVisibility: "+repo.optString("visibility","public")+"\nURL: "+repo.optString("html_url")
                        }
                    }
                    cmd.startsWith("/search repo ",true)->{
                        val target=cmd.substringAfter("/search repo ").trim()
                        val fromIndex=target.lastIndexOf(" from ")
                        val repoQuery=(if(fromIndex>=0) target.substring(0,fromIndex) else target).trim().trim('"','\'')
                        val creator=(if(fromIndex>=0) target.substring(fromIndex+6) else "").trim().trim('"','\'')
                        if(repoQuery.isBlank()) log(cmd,"Usage: /search repo Repository-Name [from Creator]")
                        else launchLookup(cmd) {
                            val q=repoQuery+" in:name"+if(creator.isBlank()) "" else " user:"+creator
                            val raw=apiGet("/search/repositories?q="+java.net.URLEncoder.encode(q,"UTF-8")+"&per_page=10")
                            val items=JSONObject(raw ?: throw IllegalStateException("GitHub search returned no response.")).optJSONArray("items") ?: JSONArray()
                            if(items.length()==0) "No public repositories found for "+repoQuery+(if(creator.isBlank()) "." else " from "+creator+".")
                            else "GitHub repository matches:\n"+(0 until items.length()).mapNotNull{idx->items.optJSONObject(idx)?.let{it.optString("full_name")+" — "+it.optString("description").ifBlank{"No description"}+" (★ "+it.optInt("stargazers_count")+")"}}.joinToString("\n")
                        }
                    }
                    cmd.startsWith("/search repos ",true)->{
                        val target=cmd.substringAfter("/search repos ").trim()
                        val fromIndex=target.lastIndexOf(" from ")
                        val query=(if(fromIndex>=0) target.substring(0,fromIndex) else target).trim().trim('"','\'')
                        val creator=(if(fromIndex>=0) target.substring(fromIndex+6) else "").trim().trim('"','\'')
                        when {
                            query.isBlank() && creator.isBlank() -> log(cmd,"Usage: /search repos query or /search repos from Creator")
                            query.isBlank() -> launchLookup(cmd) {
                                val raw=apiGet("/users/"+java.net.URLEncoder.encode(creator,"UTF-8")+"/repos?sort=updated&per_page=20")
                                    ?: throw IllegalStateException("GitHub user was not found.")
                                val items=JSONArray(raw)
                                if(items.length()==0) "No public repositories found for "+creator+"."
                                else "Public repositories from "+creator+":\n"+(0 until items.length()).mapNotNull{idx->items.optJSONObject(idx)?.let{it.optString("full_name")+" — "+it.optString("description").ifBlank{"No description"}}}.joinToString("\n")
                            }
                            else -> launchLookup(cmd) {
                                val q=query+(if(creator.isBlank()) "" else " user:"+creator)
                                val raw=apiGet("/search/repositories?q="+java.net.URLEncoder.encode(q,"UTF-8")+"&per_page=10")
                                val items=JSONObject(raw ?: throw IllegalStateException("GitHub search returned no response.")).optJSONArray("items") ?: JSONArray()
                                if(items.length()==0) "No public repositories found for "+query+(if(creator.isBlank()) "." else " from "+creator+".")
                                else "GitHub repository matches:\n"+(0 until items.length()).mapNotNull{idx->items.optJSONObject(idx)?.let{it.optString("full_name")+" — "+it.optString("description").ifBlank{"No description"}+" (★ "+it.optInt("stargazers_count")+")"}}.joinToString("\n")
                            }
                        }
                    }
                    cmd.startsWith("/search user ",true)->{
                        val query=cmd.substringAfter("/search user ").trim().trim('"','\'')
                        if(query.isBlank()) log(cmd,"Usage: /search user Creator")
                        else launchLookup(cmd) {
                            val raw=apiGet("/search/users?q="+java.net.URLEncoder.encode(query,"UTF-8")+"&per_page=10")
                            val items=JSONObject(raw ?: throw IllegalStateException("GitHub user search returned no response.")).optJSONArray("items") ?: JSONArray()
                            if(items.length()==0) "No public GitHub users found for "+query+"."
                            else "GitHub user matches:\n"+(0 until items.length()).mapNotNull{idx->items.optJSONObject(idx)?.let{it.optString("login")+" — "+it.optString("html_url")}}.joinToString("\n")
                        }
                    }
                    cmd.equals("/clear terminal",true)->{lines=listOf("> /clear terminal","Terminal cleared. Type /help to see commands.")}
                    cmd.equals("/history",true)->log(cmd,if(commandHistory.isEmpty()) "No command history yet." else commandHistory.takeLast(20).mapIndexed{i,item->(i+1).toString()+". "+item}.joinToString("\n"))
                    cmd.equals("/clear history",true)->{commandHistory=emptyList();prefs.edit().putString("command_history","[]").apply();log(cmd,"Command history cleared.")}
                    cmd.startsWith("/copy project ",true)->{
                        val repoName=cmd.substringAfter("/copy project ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(repoName,true)||it.fullName.equals(repoName,true)}
                        if(repoName.isBlank()) log(cmd,"Usage: /copy project \"Repository-Name\"")
                        else if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            val uri=Uri.parse(project.url)
                            if(uri.scheme.equals("https",true)&&uri.host.equals("github.com",true)) {
                                val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText(project.fullName,project.url))
                                log(cmd,"Copied "+project.fullName+" repository URL to the clipboard.")
                                Toast.makeText(this@MainActivity,"Repository link copied",Toast.LENGTH_SHORT).show()
                            } else log(cmd,"Blocked: saved repository URL is not a valid HTTPS GitHub link.")
                        }
                    }
                    cmd.equals("/copy history",true)->{
                        if(commandHistory.isEmpty()) log(cmd,"Command history is empty; nothing to copy.")
                        else {
                            val export=commandHistory.joinToString("\n")
                            val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("FED-MINAL command history",export))
                            log(cmd,"Copied "+commandHistory.size+" saved commands to the clipboard.")
                            Toast.makeText(this@MainActivity,"Command history copied",Toast.LENGTH_SHORT).show()
                        }
                    }
                    cmd.equals("/copy catalogue",true)->{
                        if(projects.isEmpty()) log(cmd,"Catalogue is empty; nothing to copy.")
                        else {
                            val export=sortedProjects.joinToString("\n"){it.fullName+" | "+it.url}
                            val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("FED-MINAL catalogue",export))
                            log(cmd,"Copied "+projects.size+" project entries to the clipboard.")
                            Toast.makeText(this@MainActivity,"Catalogue copied",Toast.LENGTH_SHORT).show()
                        }
                    }
                    cmd.equals("/backup catalogue",true)->{
                        val backup=writeCatalogueBackup(projects)
                        val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("FED-MINAL catalogue backup",backup))
                        log(cmd,"Created a versioned JSON backup of "+projects.size+" project(s) and copied it to the clipboard. Save the clipboard text somewhere safe.")
                        Toast.makeText(this@MainActivity,"Catalogue backup copied",Toast.LENGTH_SHORT).show()
                    }
                    cmd.equals("/restore catalogue",true)->{
                        val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val raw=runCatching { clipboard.primaryClip?.takeIf{it.itemCount>0}?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString() }.getOrNull()
                        if(raw.isNullOrBlank()) log(cmd,"Clipboard is empty. Copy a FED-MINAL catalogue backup first.")
                        else when(val result=parseCatalogueBackup(raw)) {
                            is ApiResult.Success -> {
                                pendingRestore=result.value.projects
                                pendingRestoreSkipped=result.value.skipped
                                log(cmd,"Backup validated: "+result.value.projects.size+" valid project(s), "+result.value.skipped+" skipped. Type /restore confirm to merge them into your catalogue, or /restore cancel.")
                            }
                            ApiResult.Missing -> log(cmd,"Clipboard does not contain a supported FED-MINAL catalogue backup.")
                            is ApiResult.Error -> log(cmd,"Restore rejected: "+result.message)
                        }
                    }
                    cmd.equals("/restore confirm",true)->{
                        val incoming=pendingRestore
                        if(incoming==null) log(cmd,"No restore is awaiting confirmation. Use /restore catalogue first.")
                        else {
                            val existing=projects.map{it.fullName.lowercase()}.toMutableSet()
                            val added=incoming.filter{existing.add(it.fullName.lowercase())}
                            save(projects+added)
                            pendingRestore=null
                            log(cmd,"Restore complete. Added "+added.size+" project(s); "+(incoming.size-added.size)+" already existed; "+pendingRestoreSkipped+" invalid or excluded item(s) were skipped. Existing projects were preserved.")
                            pendingRestoreSkipped=0
                        }
                    }
                    cmd.equals("/restore cancel",true)->{
                        pendingRestore=null
                        pendingRestoreSkipped=0
                        log(cmd,"Pending catalogue restore cancelled. Your catalogue was not changed.")
                    }
                    cmd.equals("/stats",true)->{
                        val downloads=readDownloads(prefs.getString("downloads","[]")!!)
                        val totalStars=projects.sumOf{it.stars}
                        log(cmd,"FED-MINAL LOCAL STATS\nSaved projects: "+projects.size+"\nCombined GitHub stars: "+totalStars+"\nTracked downloads: "+downloads.size+"\nSaved command history: "+commandHistory.size+"\nCatalogue sort: "+sortMode+"\nNo GitHub request was made.")
                    }
                    cmd.equals("/connection",true)->launchLookup(cmd) {
                        val raw=apiGet("/users/"+OWNER)
                        if(raw==null) "GitHub account was not found."
                        else {
                            val account=JSONObject(raw)
                            "GitHub API connection successful.\nAccount: "+account.optString("login",OWNER)+"\nPublic repositories: "+account.optInt("public_repos")+"\nProfile: "+account.optString("html_url")+"\nThis checks API access only; it does not change your catalogue."
                        }
                    }
                    cmd.equals("/info",true)->log(cmd,"FED-MINAL • v0.2.0 (development build)\nOwner: "+OWNER+"\nRelease browsing and APK download commands are enabled.")
                    cmd.equals("/engine",true)->log(cmd,if(RustTerminal.available) "Terminal engine: Rust native core\nBridge: JNI\nCommand parsing: native tokenization and syntax validation\nCommand execution: Kotlin Android layer" else "Terminal engine: Kotlin compatibility mode\nRust native core is not available on this device build.")
                    cmd.startsWith("/add repo ",true)->{
                        val rawTarget=cmd.substringAfter("/add repo ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val repoName=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val creator=(if(fromIndex>=0) rawTarget.substring(fromIndex+6) else "").trim().removeSurrounding("\"").removeSurrounding("'")
                        val reference=if(repoName.contains("/") && creator.isBlank()) repoName else (creator.ifBlank{OWNER})+"/"+repoName
                        when {
                            repoName.isBlank() -> log(cmd,"Usage: /add repo \"Repository-Name\" [from \"Creator\"]")
                            reference.split("/").size!=2 -> log(cmd,"Use a repository name and optional creator, or a single owner/repository reference.")
                            reference.substringAfter("/").lowercase() in excluded -> log(cmd,"That repository is excluded from FED-MINAL.")
                            else -> {
                                busy=true; append("> "+cmd); append("Looking up "+reference+" on GitHub ...")
                                scope.launch {
                                    try {
                                        when(val result=withContext(Dispatchers.IO){lookupRepository(reference)}) {
                                            is ApiResult.Success -> {
                                                val project=result.value
                                                if(projects.any{it.fullName.equals(project.fullName,true)}) append("Already in your catalogue: "+project.fullName+".")
                                                else {save(projects+project);append("Added "+project.fullName+" to your catalogue.")}
                                            }
                                            ApiResult.Missing -> append("Public repository not found: "+reference+". Check the owner and repository spelling.")
                                            is ApiResult.Error -> append("GitHub lookup failed: "+result.message)
                                        }
                                    } finally { busy=false }
                                }
                            }
                        }
                    }
                    cmd.startsWith("/add app ",true)->{
                        val repo=cmd.substringAfter("/add app ").trim().removeSurrounding("\"").removeSurrounding("'")
                        when {
                            repo.isBlank() || repo.contains("/") -> log(cmd,"Usage: /add app \"Repository-Name\"")
                            repo.lowercase() in excluded -> log(cmd,"That repository is excluded from FED-MINAL.")
                            projects.any{it.name.equals(repo,true)} -> log(cmd,"Already in your catalogue.")
                            else -> {
                                busy=true; append("> "+cmd); append("Searching GitHub for "+OWNER+"/"+repo+" ...")
                                scope.launch {
                                    try {
                                        when(val result=withContext(Dispatchers.IO){lookupRepository(repo)}) {
                                            is ApiResult.Success -> {
                                                val p=result.value
                                                if(projects.any{it.fullName.equals(p.fullName,true)}) append("Already in your catalogue.")
                                                else {save(projects+p);append("Added "+p.fullName+" to your catalogue.")}
                                            }
                                            ApiResult.Missing -> append("Repository not found under "+OWNER+".")
                                            is ApiResult.Error -> append("GitHub lookup failed: "+result.message)
                                        }
                                    } finally { busy=false }
                                }
                            }
                        }
                    }
                    cmd.startsWith("/open repo ",true)->{
                        val repo=cmd.substringAfter("/open repo ").trim().trim('"','\'')
                        val project=projects.firstOrNull{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            val uri=Uri.parse(project.url)
                            if(uri.scheme.equals("https",true)&&uri.host.equals("github.com",true)) {
                                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,uri)) }
                                    .onSuccess { log(cmd,"Opening "+project.fullName+" on GitHub.") }
                                    .onFailure { log(cmd,"Could not open the repository link.") }
                            } else log(cmd,"Blocked: saved repository URL is not a valid HTTPS GitHub link.")
                        }
                    }
                    cmd.startsWith("/open releases ",true)->{
                        val repo=cmd.substringAfter("/open releases ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(repo.isBlank()) log(cmd,"Usage: /open releases \"Repository-Name\"")
                        else if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            val uri=Uri.parse("https://github.com/"+project.fullName+"/releases")
                            if(uri.scheme.equals("https",true)&&uri.host.equals("github.com",true)) {
                                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,uri)) }
                                    .onSuccess { log(cmd,"Opening releases for "+project.fullName+" on GitHub. No download was started.") }
                                    .onFailure { log(cmd,"Could not open the project's releases page.") }
                            } else log(cmd,"Blocked: saved repository details are not a valid GitHub destination.")
                        }
                    }
                    cmd.startsWith("/project open ",true)->{
                        val repo=cmd.substringAfter("/project open ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            selectedProject=project
                            projectReleaseText="Release information has not been loaded yet."
                            log(cmd,"Opened project details for "+project.fullName+".")
                        }
                    }
                    cmd.startsWith("/project info ",true)->{
                        val repo=cmd.substringAfter("/project info ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else log(cmd,"PROJECT INFO\nName: "+project.name+"\nRepository: "+project.fullName+"\nDescription: "+project.description.ifBlank{"No description"}+"\nStars: "+project.stars+"\nURL: "+project.url+"\nUse /project refresh to update saved metadata.")
                    }
                    cmd.startsWith("/project check ",true)->{
                        val repo=cmd.substringAfter("/project check ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(repo.isBlank()) log(cmd,"Usage: /project check \"Repository-Name\"")
                        else if(project==null) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            busy=true; append("> "+cmd); append("Checking "+project.fullName+" on GitHub ...")
                            scope.launch {
                                try {
                                    when(val result=withContext(Dispatchers.IO){lookupRepository(project.fullName)}) {
                                        is ApiResult.Success -> {
                                            val latest=result.value
                                            val changes=mutableListOf<String>()
                                            if(latest.description!=project.description) changes.add("Description has changed.")
                                            if(latest.stars!=project.stars) changes.add("Stars: "+project.stars+" -> "+latest.stars)
                                            if(latest.url!=project.url) changes.add("Repository URL has changed.")
                                            append(if(changes.isEmpty()) "No metadata changes detected for "+project.fullName+"." else "GitHub metadata changes for "+project.fullName+":\n"+changes.joinToString("\n")+"\nUse /project refresh to save the latest details.")
                                        }
                                        ApiResult.Missing -> append("Repository was not found on GitHub.")
                                        is ApiResult.Error -> append("Check failed: "+result.message)
                                    }
                                } finally { busy=false }
                            }
                        }
                    }
                    cmd.startsWith("/project refresh ",true)->{
                        val repo=cmd.substringAfter("/project refresh ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val index=projects.indexOfFirst{it.name.equals(repo,true)||it.fullName.equals(repo,true)}
                        if(index<0) log(cmd,"Project not found in catalogue. Add it first with /add app.")
                        else {
                            busy=true; append("> "+cmd); append("Refreshing "+projects[index].fullName+" from GitHub ...")
                            scope.launch {
                                try {
                                    val projectFullName=projects[index].fullName
                                    when(val result=withContext(Dispatchers.IO){lookupRepository(projectFullName)}) {
                                        is ApiResult.Success -> {
                                            val updated=projects.toMutableList()
                                            val currentIndex=updated.indexOfFirst{it.fullName.equals(result.value.fullName,true)}
                                            if(currentIndex>=0) {
                                                updated[currentIndex]=result.value
                                                save(updated)
                                                if(selectedProject?.fullName.equals(result.value.fullName,true)) selectedProject=result.value
                                                append("Project details refreshed: "+result.value.fullName)
                                            } else append("Project is no longer in the catalogue; refresh was not applied.")
                                        }
                                        ApiResult.Missing -> append("Repository not found on GitHub.")
                                        is ApiResult.Error -> append("Refresh failed: "+result.message)
                                    }
                                } finally { busy=false }
                            }
                        }
                    }
                    cmd.equals("/remove confirm",true)->{
                        val name=pendingRemoval
                        if(name==null) log(cmd,"No pending removal. Use /remove app \"Repository-Name\" first.")
                        else {
                            val next=projects.filterNot{it.name.equals(name,true)||it.fullName.equals(name,true)}
                            save(next)
                            pendingRemoval=null
                            log(cmd,"Removed "+name+" from your catalogue. The GitHub repository was not affected.")
                        }
                    }
                    cmd.equals("/remove cancel",true)->{
                        pendingRemoval=null
                        log(cmd,"Pending removal cancelled.")
                    }
                    cmd.startsWith("/remove app ",true)->{
                        val name=cmd.substringAfter("/remove app ").trim().removeSurrounding("\"").removeSurrounding("'")
                        val project=projects.firstOrNull{it.name.equals(name,true)||it.fullName.equals(name,true)}
                        if(project==null) log(cmd,"Project not found in catalogue.")
                        else {pendingRemoval=project.name;log(cmd,"Confirm removal of "+project.fullName+"? This only removes it from FED-MINAL, not GitHub. Type /remove confirm to continue or /remove cancel to keep it.")}
                    }
                    cmd.startsWith("/versions",true)->{
                        val target=cmd.removePrefix("/versions").trim()
                        val fullName=resolveRepositoryTarget(target,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> if(result.value.isEmpty()) "No published releases found for "+fullName+"." else "Published releases for "+fullName+":\n"+result.value.joinToString("\n"){it.tag+" — "+it.title+" ("+it.date+")"}
                                ApiResult.Missing -> "No releases found for "+fullName+"."
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.startsWith("/changelog",true)->{
                        val target=cmd.removePrefix("/changelog").trim()
                        val fullName=resolveRepositoryTarget(target,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> result.value.firstOrNull()?.let{"Latest release for "+fullName+": "+it.tag+"\n"+it.notes.ifBlank{"No release notes provided."}} ?: "No published release notes found."
                                ApiResult.Missing -> "No published releases found for "+fullName+"."
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.startsWith("/release assets ",true)->{
                        val rawTarget=cmd.substringAfter("/release assets ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val version=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val targetRepo=if(fromIndex>=0) rawTarget.substring(fromIndex+6).trim().removeSurrounding("\"").removeSurrounding("'") else ""
                        val fullName=resolveRepositoryTarget(if(targetRepo.isBlank()) "" else targetRepo,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else if(version.isBlank()) log(cmd,"Usage: /release assets \"latest\" [from \"Repository-Name\"]")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> {
                                    val release=if(version.equals("latest",true)) result.value.firstOrNull() else result.value.firstOrNull{it.tag.equals(version,true)||it.tag.removePrefix("v").equals(version.removePrefix("v"),true)}
                                    if(release==null) "Release not found: "+version
                                    else if(release.assets.isEmpty()) "Release "+release.tag+" has no uploaded assets."
                                    else "Assets in "+fullName+" "+release.tag+":\n"+release.assets.joinToString("\n"){it.name+" — "+formatBytes(it.size)+" — "+it.downloads+" downloads"+if(it.name.endsWith(".apk",true)) " [APK]" else ""}
                                }
                                ApiResult.Missing -> "No published releases found for "+fullName+".\n"
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.startsWith("/open release ",true)->{
                        val rawTarget=cmd.substringAfter("/open release ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val version=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val targetRepo=if(fromIndex>=0) rawTarget.substring(fromIndex+6).trim().removeSurrounding("\"").removeSurrounding("'") else ""
                        val fullName=resolveRepositoryTarget(if(targetRepo.isBlank()) "" else targetRepo,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else if(version.isBlank()) log(cmd,"Usage: /open release \"latest\" [from \"Repository-Name\"]")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> {
                                    val release=if(version.equals("latest",true)) result.value.firstOrNull() else result.value.firstOrNull{it.tag.equals(version,true)||it.tag.removePrefix("v").equals(version.removePrefix("v"),true)}
                                    if(release==null) "Release not found: "+version
                                    else {
                                        val releaseUri=Uri.parse(release.url)
                                        if(!releaseUri.scheme.equals("https",true)||!releaseUri.host.equals("github.com",true)) {
                                            "Blocked: GitHub returned an unexpected or insecure release URL."
                                        } else {
                                            withContext(Dispatchers.Main) {
                                                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,releaseUri))
                                            }
                                            "Opening "+fullName+" release "+release.tag+" in your browser. No download was started."
                                        }
                                    }
                                }
                                ApiResult.Missing -> "No published releases found for "+fullName+"."
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.startsWith("/copy release ",true)->{
                        val rawTarget=cmd.substringAfter("/copy release ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val version=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val targetRepo=if(fromIndex>=0) rawTarget.substring(fromIndex+6).trim().removeSurrounding("\"").removeSurrounding("'") else ""
                        val fullName=resolveRepositoryTarget(if(targetRepo.isBlank()) "" else targetRepo,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else if(version.isBlank()) log(cmd,"Usage: /copy release \"latest\" [from \"Repository-Name\"]")
                        else {
                            busy=true; append("> "+cmd); append("Finding release link for "+fullName+" ...")
                            scope.launch {
                                try {
                                    when(val result=withContext(Dispatchers.IO){fetchReleases(fullName)}) {
                                        is ApiResult.Success -> {
                                            val release=if(version.equals("latest",true)) result.value.firstOrNull() else result.value.firstOrNull{it.tag.equals(version,true)||it.tag.removePrefix("v").equals(version.removePrefix("v"),true)}
                                            if(release==null) append("Release not found: "+version)
                                            else {
                                                val releaseUri=Uri.parse(release.url)
                                                if(!releaseUri.scheme.equals("https",true)||!releaseUri.host.equals("github.com",true)) append("Blocked: GitHub returned an unexpected or insecure release URL.")
                                                else {
                                                    val clipboard=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    clipboard.setPrimaryClip(ClipData.newPlainText(fullName+" "+release.tag,release.url))
                                                    append("Copied "+fullName+" release "+release.tag+" link to the clipboard.")
                                                    Toast.makeText(this@MainActivity,"Release link copied",Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                        ApiResult.Missing -> append("No published releases found for "+fullName+".")
                                        is ApiResult.Error -> append("GitHub error: "+result.message)
                                    }
                                } finally { busy=false }
                            }
                        }
                    }
                    cmd.equals("/download folder",true)->{ folderPicker.launch(downloadFolderUri?.let{Uri.parse(it)}); log(cmd,"Choose a folder for downloaded release assets.") }
                    cmd.startsWith("/download asset ",true)->{
                        val rawTarget=cmd.substringAfter("/download asset ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val assetName=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val targetRepo=if(fromIndex>=0) rawTarget.substring(fromIndex+6).trim().removeSurrounding("\"").removeSurrounding("'") else ""
                        val fullName=resolveRepositoryTarget(targetRepo,projects)
                        if(fullName==null) log(cmd,"Usage: /download asset \"filename.zip\" from \"Creator/Repository\"")
                        else if(assetName.isBlank()) log(cmd,"Specify the exact release asset filename.")
                        else if(downloadFolderUri.isNullOrBlank()) log(cmd,"No download folder selected. Use /download folder first.")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> {
                                    val release=result.value.firstOrNull()
                                    val asset=release?.assets?.firstOrNull{it.name.equals(assetName,true)}
                                    if(release==null) "No published releases found for "+fullName+"."
                                    else if(asset==null) "Asset not found in latest release "+release.tag+": "+assetName
                                    else if(!isSafeGitHubAssetUrl(asset.url)) "Download blocked: GitHub returned an unexpected or insecure asset URL."
                                    else if(asset.size>LARGE_DOWNLOAD_CONFIRM_BYTES) {
                                        withContext(Dispatchers.Main) { pendingLargeDownload=PendingLargeDownload(fullName,asset) }
                                        "This asset is over 1 GB. Confirm the download in the popup to continue; FED-MINAL will not block it."
                                    } else {
                                        val records=readDownloads(prefs.getString("downloads","[]")!!)
                                        val existing=records.firstOrNull{it.name.equals(asset.name,true)&&it.status in setOf("Queued","Downloading")}
                                        if(existing!=null) "A download for "+asset.name+" is already active. Check /downloads."
                                        else {
                                            withContext(Dispatchers.Main) { beginDownload(fullName,asset) }
                                            "Download queued: "+asset.name+". Track it in the download panel."
                                        }
                                    }
                                }
                                ApiResult.Missing -> "No published releases found for "+fullName+"."
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.startsWith("/download version ",true)->{
                        val rawTarget=cmd.substringAfter("/download version ").trim()
                        val fromIndex=rawTarget.lastIndexOf(" from ")
                        val version=(if(fromIndex>=0) rawTarget.substring(0,fromIndex) else rawTarget).trim().removeSurrounding("\"").removeSurrounding("'")
                        val targetRepo=if(fromIndex>=0) rawTarget.substring(fromIndex+6).trim().removeSurrounding("\"").removeSurrounding("'") else ""
                        val fullName=resolveRepositoryTarget(if(targetRepo.isBlank()) "" else targetRepo,projects)
                        if(fullName==null) log(cmd,"Project not found. Add it first with /add app.")
                        else if(version.isBlank()) log(cmd,"Usage: /download version \"latest\" [from \"Repository-Name\"]")
                        else if(downloadFolderUri.isNullOrBlank()) log(cmd,"No download folder selected. Use /download folder first.")
                        else launchLookup(cmd) {
                            when(val result=fetchReleases(fullName)) {
                                is ApiResult.Success -> {
                                    val release=if(version.equals("latest",true)) result.value.firstOrNull() else result.value.firstOrNull{it.tag.equals(version,true)||it.tag.removePrefix("v").equals(version.removePrefix("v"),true)}
                                    if(release==null) "Release not found: "+version
                                    else {
                                        val apk=release.assets.firstOrNull{it.name.endsWith(".apk",true)}
                                        if(apk==null) "Release "+release.tag+" has no APK asset."
                                        else if(!isSafeGitHubAssetUrl(apk.url)) "Download blocked: GitHub returned an unexpected or insecure APK URL."
                                        else if(apk.size>LARGE_DOWNLOAD_CONFIRM_BYTES) {
                                            withContext(Dispatchers.Main) { pendingLargeDownload=PendingLargeDownload(fullName,apk) }
                                            "This APK is over 1 GB. Confirm the download in the popup to continue; FED-MINAL will not block it."
                                        } else {
                                            val records=readDownloads(prefs.getString("downloads","[]")!!)
                                            val existing=records.firstOrNull{it.name.equals(apk.name,true)&&it.status in setOf("Queued","Downloading")}
                                            if(existing!=null) "A download for "+apk.name+" is already active. Check /downloads."
                                            else {
                                                withContext(Dispatchers.Main) { beginDownload(fullName,apk) }
                                                "Download queued: "+apk.name+". Track it in the download panel."
                                            }
                                        }
                                    }
                                }
                                ApiResult.Missing -> "No published releases found for "+fullName+"."
                                is ApiResult.Error -> "GitHub error: "+result.message
                            }
                        }
                    }
                    cmd.equals("/downloads clear confirm",true)->{
                        val target=pendingDownloadClear
                        if(target==null) log(cmd,"No download-record cleanup is awaiting confirmation.")
                        else {
                            val records=readDownloads(prefs.getString("downloads","[]")!!)
                            val kept=records.filterNot{it.status.equals(target,true)}
                            val removed=records.size-kept.size
                            prefs.edit().putString("downloads",writeDownloads(kept)).apply()
                            pendingDownloadClear=null
                            log(cmd,"Removed "+removed+" "+target+" download record(s). APK files in your selected folder were not changed.")
                        }
                    }
                    cmd.equals("/downloads clear cancel",true)->{
                        pendingDownloadClear=null
                        log(cmd,"Download-record cleanup cancelled. Nothing was changed.")
                    }
                    cmd.startsWith("/downloads clear ",true)->{
                        val target=cmd.substringAfter("/downloads clear ").trim().lowercase()
                        if(target !in setOf("completed","failed")) log(cmd,"Usage: /downloads clear completed|failed")
                        else {
                            val count=readDownloads(prefs.getString("downloads","[]")!!).count{it.status.equals(target,true)}
                            if(count==0) log(cmd,"There are no "+target+" download records to clear.")
                            else {
                                pendingDownloadClear=target
                                log(cmd,"This will remove "+count+" "+target+" record(s) from FED-MINAL only. APK files will NOT be deleted. Type /downloads clear confirm to proceed or /downloads clear cancel to keep them.")
                            }
                        }
                    }
                    cmd.equals("/downloads",true)->{
                        val records=readDownloads(prefs.getString("downloads","[]")!!)
                        if(records.isEmpty()) log(cmd,"No FED-MINAL downloads have been started on this device.")
                        else {
                            val report=records.takeLast(20).map { record -> record.name+" — "+record.status }
                            log(cmd,report.joinToString("\n"))
                        }
                    }
                    else->log(cmd,"Unknown command. Type /help.")
                }
            }
            MaterialTheme(colorScheme=darkColorScheme(primary=blue,background=bg,surface=panel,onSurface=Color.White)) {
                Column(Modifier.fillMaxSize().background(bg).padding(18.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                        Image(painter=painterResource(R.drawable.ic_fedminal_logo),contentDescription="FED-MINAL logo",modifier=Modifier.size(48.dp))
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                            Text("FED-MINAL",color=Color.White,fontSize=25.sp,fontFamily=FontFamily.Monospace)
                            Text("GITHUB PROJECT TERMINAL",color=blue,fontSize=10.sp,letterSpacing=1.6.sp)
                        }
                        TextButton(onClick={showSettings=true}) { Text("SETTINGS",color=blue,fontSize=11.sp) }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("PROJECT CATALOGUE",color=muted,fontSize=11.sp)
                        Spacer(Modifier.weight(1f)); Text(projects.size.toString()+" ADDED",color=blue,fontSize=10.sp)
                    }
                    if(projects.isNotEmpty()) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text("SORT",color=muted,fontSize=10.sp)
                            listOf("name" to "NAME","stars" to "STARS","recent" to "ADDED").forEach { (mode,label) ->
                                Text(label,color=if(sortMode==mode) blue else muted,fontSize=10.sp,modifier=Modifier.clickable{sortMode=mode; prefs.edit().putString("sort_mode",mode).apply()}.background(if(sortMode==mode) Color(0xFF142A43) else panel,RoundedCornerShape(7.dp)).padding(horizontal=10.dp,vertical=6.dp))
                            }
                        }
                    }
                    if(projects.isEmpty()) {
                        Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(14.dp)).padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text("No projects yet",color=Color.White,fontSize=17.sp)
                            Text("Add a repository using the terminal below.",color=muted,fontSize=12.sp)
                        }
                    } else LazyColumn(Modifier.heightIn(max=210.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(sortedProjects,key={it.fullName}) { p ->
                            Row(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(12.dp)).clickable { selectedProject=p; projectReleaseText="Release information has not been loaded yet." }.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                                AsyncImage(model=p.icon,contentDescription=p.name+" icon",modifier=Modifier.size(42.dp).background(Color(0xFF1C2B40),CircleShape))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) { Text(p.name,color=Color.White,fontSize=14.sp); Text(p.description.ifBlank{p.fullName},color=muted,fontSize=11.sp,maxLines=2) }
                                Text("★ "+p.stars,color=blue,fontSize=11.sp)
                            }
                        }
                    }
                    if(downloadUi!=null) {
                        val d=downloadUi!!
                        Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(12.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(d.name,color=Color.White,fontSize=12.sp,maxLines=1)
                                    Text(d.repository+" • "+d.name.substringAfterLast(".", "file").uppercase(),color=muted,fontSize=10.sp)
                                }
                                Text(d.status.uppercase(),color=if(d.status=="Failed"||d.status=="Cancelled") Color(0xFFFF8585) else blue,fontSize=10.sp)
                            }
                            val progress=if(d.total>0L) (d.downloaded.toFloat()/d.total.toFloat()).coerceIn(0f,1f) else 0f
                            LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth(),color=blue)
                            val pct=if(d.total>0L) String.format(java.util.Locale.US,"%.1f%%",progress*100f) else "Size unknown"
                            val speedText=if(d.speed>0L) formatBytes(d.speed)+"/s" else "—"
                            val etaText=if(d.etaSeconds>=0L && d.speed>0L) formatDuration(d.etaSeconds)+" left" else "ETA unavailable"
                            Text(formatBytes(d.downloaded)+" / "+(if(d.total>0L) formatBytes(d.total) else "unknown")+" • "+pct+" • "+speedText+" • "+etaText,color=muted,fontSize=10.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick={activeDownloadControl?.pause();downloadUi=downloadUi?.copy(status="Pausing")},enabled=d.status=="Downloading"||d.status=="Starting"){Text("PAUSE",color=blue)}
                                TextButton(onClick={activeDownloadControl?.resume();downloadUi=downloadUi?.copy(status="Resuming")},enabled=d.status=="Paused"||d.status=="Pausing"){Text("RESUME",color=blue)}
                                TextButton(onClick={activeDownloadControl?.cancel();downloadUi=downloadUi?.copy(status="Cancelling")},enabled=d.status=="Downloading"||d.status=="Paused"||d.status=="Starting"||d.status=="Resuming"){Text("CANCEL",color=Color(0xFFFF8585))}
                            }
                        }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("TERMINAL",color=muted,fontSize=11.sp); Spacer(Modifier.weight(1f))
                        if(busy) CircularProgressIndicator(Modifier.size(14.dp),color=blue,strokeWidth=2.dp)
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF050910),RoundedCornerShape(14.dp)).padding(14.dp)) {
                        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                            items(lines){line->Text(line,color=if(line.startsWith(">"))blue else Color(0xFFD2DCE8),fontSize=12.sp,fontFamily=FontFamily.Monospace,lineHeight=18.sp)}
                        }
                        HorizontalDivider(color=Color(0xFF23344A))
                        Row(Modifier.padding(top=9.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text("›",color=blue,fontSize=20.sp); Spacer(Modifier.width(8.dp))
                            BasicTextField(value=command,onValueChange={command=it},modifier=Modifier.weight(1f),singleLine=true,visualTransformation=if(command.trimStart().startsWith("/register",true)||(command.trimStart().startsWith("/login",true)&&!command.trim().equals("/login github",true))) PasswordVisualTransformation() else VisualTransformation.None,cursorBrush=SolidColor(blue),
                                textStyle=TextStyle(color=Color.White,fontSize=13.sp,fontFamily=FontFamily.Monospace),
                                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                                keyboardActions=KeyboardActions(onSend={runCommand(command);command=""}),
                                decorationBox={inner->if(command.isEmpty())Text("Enter command...",color=muted,fontSize=13.sp);inner()})
                            TextButton(onClick={runCommand(command);command=""},enabled=!busy){Text("RUN",color=blue)}
                        }
                    }
                    Text("GITHUB API CONNECTED • FEDIBETI",color=muted,fontSize=9.sp)
                }
                if(downloadFolderUri.isNullOrBlank()) {
                    AlertDialog(
                        onDismissRequest={},
                        title={Text("Choose download folder",color=Color.White)},
                        text={Text("Select where FED-MINAL should save downloaded APK files. You can change this later with /download folder.",color=muted)},
                        confirmButton={TextButton(onClick={folderPicker.launch(null)}){Text("CHOOSE FOLDER",color=blue)}}
                    )
                }
                if(showSettings) {
                    Dialog(onDismissRequest={showSettings=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("SETTINGS",color=Color.White,fontSize=22.sp,fontFamily=FontFamily.Monospace)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick={showSettings=false}) { Text("CLOSE",color=blue) }
                            }
                            Text("ACCOUNT",color=blue,fontSize=11.sp)
                            Text("FED-MINAL online account. Registration uses a username and password; no email is collected.",color=muted,fontSize=13.sp)
                            Button(onClick={showAccount=true},modifier=Modifier.fillMaxWidth()) { Text("OPEN ACCOUNT PANEL") }
                            if(accountInfo?.optString("role")=="creator") {
                                Button(onClick={showSettings=false;runCommand("/creator")},modifier=Modifier.fillMaxWidth()) {
                                    Text("CREATOR PANEL")
                                }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("DOWNLOADS",color=blue,fontSize=11.sp)
                            Text("Choose where downloaded APK files are saved.",color=muted,fontSize=13.sp)
                            Text("Current folder: "+if(downloadFolderUri.isNullOrBlank()) "Not selected" else "A folder is selected",color=Color.White,fontSize=12.sp)
                            Button(onClick={showSettings=false;folderPicker.launch(null)},modifier=Modifier.fillMaxWidth()) { Text("CHANGE DOWNLOAD FOLDER") }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("CATALOGUE",color=blue,fontSize=11.sp)
                            Text("Default sorting: "+sortMode.uppercase(),color=Color.White,fontSize=13.sp)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                listOf("name" to "NAME","stars" to "STARS","recent" to "ADDED").forEach { (mode,label) ->
                                    TextButton(onClick={sortMode=mode;prefs.edit().putString("sort_mode",mode).apply()}) { Text(label,color=if(sortMode==mode) blue else muted) }
                                }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("TERMINAL",color=blue,fontSize=11.sp)
                            Text("Command history: "+commandHistory.size+" saved commands",color=Color.White,fontSize=13.sp)
                            OutlinedButton(onClick={commandHistory=emptyList();prefs.edit().putString("command_history","[]").apply()},modifier=Modifier.fillMaxWidth()) { Text("CLEAR COMMAND HISTORY") }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("FED-MINAL • v0.2.0 in development",color=Color.White,fontSize=13.sp)
                            Text("Created by FEDIBETI. Public GitHub repositories only.",color=muted,fontSize=11.sp)
                        }
                    }
                }
                if(showCreatorDashboard) {
                    Dialog(onDismissRequest={showCreatorDashboard=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            val staffRole=accountInfo?.optString("role").orEmpty()
                            val staffIsCreator=staffRole=="creator"
                            val staffCanManageUsers=staffRole=="creator" || staffRole=="admin"
                            val staffCanViewOverview=staffCanManageUsers
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text((accountInfo?.optString("role")?.uppercase() ?: "STAFF")+" DASHBOARD",color=Color.White,fontSize=20.sp,fontFamily=FontFamily.Monospace)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick={showCreatorDashboard=false}) { Text("CLOSE",color=blue) }
                            }
                            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                    if(staffCanViewOverview) TextButton(onClick={staffDashboardTab="OVERVIEW"},modifier=Modifier.weight(1f)) { Text("OVERVIEW",color=if(staffDashboardTab=="OVERVIEW") blue else muted,fontSize=9.sp) }
                                    if(staffCanManageUsers) TextButton(onClick={staffDashboardTab="USERS"},modifier=Modifier.weight(1f)) { Text("USERS",color=if(staffDashboardTab=="USERS") blue else muted,fontSize=9.sp) }
                                    TextButton(onClick={staffDashboardTab="REPORTS"},modifier=Modifier.weight(1f)) { Text("REPORTS",color=if(staffDashboardTab=="REPORTS") blue else muted,fontSize=9.sp) }
                                }
                                if(staffIsCreator) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                    TextButton(onClick={staffDashboardTab="APPEALS"},modifier=Modifier.weight(1f)) { Text("APPEALS",color=if(staffDashboardTab=="APPEALS") blue else muted,fontSize=9.sp) }
                                    TextButton(onClick={staffDashboardTab="NETWORKS"},modifier=Modifier.weight(1f)) { Text("NETWORKS",color=if(staffDashboardTab=="NETWORKS") blue else muted,fontSize=9.sp) }
                                    TextButton(onClick={staffDashboardTab="SECURITY"},modifier=Modifier.weight(1f)) { Text("SECURITY",color=if(staffDashboardTab=="SECURITY") blue else muted,fontSize=9.sp) }
                                    TextButton(onClick={staffDashboardTab="STAFF"},modifier=Modifier.weight(1f)) { Text("STAFF",color=if(staffDashboardTab=="STAFF") blue else muted,fontSize=9.sp) }
                                    TextButton(onClick={staffDashboardTab="RELEASES"},modifier=Modifier.weight(1f)) { Text("RELEASES",color=if(staffDashboardTab=="RELEASES") blue else muted,fontSize=9.sp) }
                                }
                                if(staffIsCreator) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                    TextButton(onClick={staffDashboardTab="SYSTEM"},modifier=Modifier.weight(1f)) { Text("SYSTEM",color=if(staffDashboardTab=="SYSTEM") blue else muted,fontSize=9.sp) }
                                }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            if(staffCanViewOverview && staffDashboardTab=="OVERVIEW") {
                            Text("OVERVIEW",color=blue,fontSize=11.sp)
                            Text("SECURITY & AUDIT LOG",color=blue,fontSize=11.sp)
                            Text("Recent account and moderation events. Raw IP addresses are not displayed.",color=muted,fontSize=11.sp)
                            TextButton(onClick={
                                if(accountBusy) return@TextButton
                                accountBusy=true
                                scope.launch {
                                    try {
                                        val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/audit","GET",token=accountToken)}
                                        val array=result.optJSONArray("events")
                                        creatorAudit=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                        creatorMessage="Audit log refreshed."
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not load audit log." }
                                    finally { accountBusy=false }
                                }
                            }) { Text("REFRESH AUDIT LOG",color=blue) }
                            if(creatorAudit.isEmpty()) Text("No audit events returned.",color=muted,fontSize=12.sp)
                            creatorAudit.take(20).forEach { event ->
                                Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(8.dp)).padding(9.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                    Text(event.optString("action"),color=Color.White,fontSize=12.sp)
                                    Text(event.optString("target_type")+" • "+event.optString("target_id"),color=muted,fontSize=10.sp)
                                    Text("Time: "+event.optString("created_at"),color=muted,fontSize=10.sp)
                                    val details=event.optString("details_json")
                                    if(details.isNotBlank() && details!="{}") Text(details.take(240),color=muted,fontSize=10.sp)
                                }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("PLATFORM ANALYTICS",color=blue,fontSize=11.sp)
                            Text("Registered users: "+(creatorStats?.optInt("users")?.toString() ?: "—"),color=Color.White,fontSize=14.sp)
                            Text("Active accounts: "+(creatorStats?.optInt("active")?.toString() ?: "—")+"  •  Suspended: "+(creatorStats?.optInt("suspended")?.toString() ?: "—")+"  •  Banned: "+(creatorStats?.optInt("banned")?.toString() ?: "—"),color=muted,fontSize=12.sp)
                            Text("New accounts (7 days): "+(creatorStats?.optInt("newUsers7d")?.toString() ?: "—"),color=Color.White,fontSize=13.sp)
                            Text("Active sessions: "+(creatorStats?.optInt("activeSessions")?.toString() ?: "—"),color=Color.White,fontSize=13.sp)
                            Text("Reports awaiting review: "+(creatorStats?.optInt("pendingReports")?.toString() ?: "—")+"  •  Appeals: "+(creatorStats?.optInt("pendingAppeals")?.toString() ?: "—"),color=Color.White,fontSize=13.sp)
                            TextButton(onClick={
                                if(accountBusy) return@TextButton
                                accountBusy=true
                                scope.launch {
                                    try {
                                        creatorStats=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/overview","GET",token=accountToken)}
                                        creatorMessage="Platform analytics refreshed."
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not refresh analytics." }
                                    finally { accountBusy=false }
                                }
                            }) { Text("REFRESH ANALYTICS",color=blue) }
                            HorizontalDivider(color=Color(0xFF23344A))
                            }
                            if(staffIsCreator && staffDashboardTab=="APPEALS") {
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text("ACCOUNT APPEALS",color=blue,fontSize=11.sp)
                            TextButton(onClick={
                                if(accountBusy) return@TextButton
                                accountBusy=true
                                scope.launch {
                                    try {
                                        val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/appeals?status=open","GET",token=accountToken)}
                                        val array=result.optJSONArray("appeals")
                                        creatorAppeals=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                        creatorMessage="Appeals refreshed."
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not load appeals." }
                                    finally { accountBusy=false }
                                }
                            }) { Text("REFRESH APPEALS",color=blue) }
                            if(creatorAppeals.isEmpty()) Text("No open appeals.",color=muted,fontSize=12.sp)
                            creatorAppeals.forEach { appeal ->
                                Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text(appeal.optString("username")+" • "+appeal.optString("status"),color=Color.White,fontSize=13.sp)
                                    Text(appeal.optString("message"),color=muted,fontSize=12.sp)
                                    Text("Appeal ID: "+appeal.optString("id"),color=muted,fontSize=10.sp)
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                        listOf("reviewing","approved","denied").forEach { status ->
                                            TextButton(onClick={
                                                if(accountBusy) return@TextButton
                                                accountBusy=true
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/appeal/review","POST",JSONObject().put("appealId",appeal.optString("id")).put("status",status).put("note",creatorReason.trim()),accountToken)}
                                                        creatorAppeals=creatorAppeals.filterNot{it.optString("id")==appeal.optString("id")}
                                                        creatorMessage=appeal.optString("username")+" appeal "+status+"."
                                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not update appeal." }
                                                    finally { accountBusy=false }
                                                }
                                            }) { Text(status.uppercase(),color=blue,fontSize=10.sp) }
                                        }
                                    }
                                }
                            }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            if(staffDashboardTab=="REPORTS") {
                            Text("OPEN REPORTS",color=blue,fontSize=11.sp)
                            TextButton(onClick={
                                if(accountBusy) return@TextButton
                                accountBusy=true
                                scope.launch {
                                    try {
                                        val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/reports?status=open","GET",token=accountToken)}
                                        val array=result.optJSONArray("reports")
                                        creatorReports=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                        creatorMessage="Open reports refreshed."
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not load reports." }
                                    finally { accountBusy=false }
                                }
                            }) { Text("REFRESH REPORTS",color=blue) }
                            if(creatorReports.isEmpty()) Text("No open reports.",color=muted,fontSize=12.sp)
                            creatorReports.forEach { report ->
                                Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text(report.optString("category").uppercase()+" • "+report.optString("status"),color=blue,fontSize=12.sp)
                                    Text("From: "+report.optString("reporter_username")+"  About: "+report.optString("target_username"),color=Color.White,fontSize=12.sp)
                                    Text(report.optString("description"),color=muted,fontSize=12.sp)
                                    Text("Report ID: "+report.optString("id"),color=muted,fontSize=10.sp)
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                        listOf("reviewing","resolved","dismissed").forEach { status ->
                                            TextButton(onClick={
                                                if(accountBusy) return@TextButton
                                                accountBusy=true
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/report/review","POST",JSONObject().put("reportId",report.optString("id")).put("status",status).put("note",creatorReason.trim()),accountToken)}
                                                        creatorReports=creatorReports.filterNot{it.optString("id")==report.optString("id")}
                                                        creatorMessage="Report marked "+status+"."
                                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not update report." }
                                                    finally { accountBusy=false }
                                                }
                                            }) { Text(status.uppercase(),color=blue,fontSize=10.sp) }
                                        }
                                    }
                                }
                            }
                            }
                            if(staffIsCreator && staffDashboardTab=="RELEASES") {
                                Text("RELEASES & ANNOUNCEMENTS",color=blue,fontSize=11.sp)
                                Text("Release history and announcement feed are read from the public FED-MINAL GitHub repository. Publishing a release still happens through GitHub Releases.",color=muted,fontSize=11.sp)
                                TextButton(onClick={
                                    if(accountBusy) return@TextButton
                                    accountBusy=true
                                    scope.launch {
                                        try {
                                            val releaseRaw=withContext(Dispatchers.IO){apiGet("/repos/FEDIBETI/FED-MINAL/releases?per_page=10")}
                                            val runRaw=withContext(Dispatchers.IO){apiGet("/repos/FEDIBETI/FED-MINAL/actions/runs?per_page=5")}
                                            val releaseArray=if(releaseRaw.isNullOrBlank()) JSONArray() else JSONArray(releaseRaw)
                                            creatorReleases=(0 until releaseArray.length()).mapNotNull{releaseArray.optJSONObject(it)}
                                            val runsObject=if(runRaw.isNullOrBlank()) JSONObject() else JSONObject(runRaw)
                                            val runArray=runsObject.optJSONArray("workflow_runs") ?: JSONArray()
                                            creatorWorkflowRuns=(0 until runArray.length()).mapNotNull{runArray.optJSONObject(it)}
                                            creatorMessage="Release history and workflow status refreshed."
                                        } catch(e:Exception) { creatorMessage=e.message ?: "Could not load release information." }
                                        finally { accountBusy=false }
                                    }
                                }) { Text("REFRESH RELEASES & BUILDS",color=blue) }
                                Text("LATEST RELEASE",color=blue,fontSize=11.sp)
                                val latestRelease=creatorReleases.firstOrNull()
                                if(latestRelease==null) Text("No published releases loaded. Refresh to check.",color=muted,fontSize=12.sp)
                                else {
                                    Text(latestRelease.optString("name").ifBlank{latestRelease.optString("tag_name")},color=Color.White,fontSize=15.sp)
                                    Text(latestRelease.optString("tag_name")+" • "+latestRelease.optString("published_at"),color=muted,fontSize=10.sp)
                                    Text(latestRelease.optString("body").take(1200).ifBlank{"No release notes provided."},color=Color.White,fontSize=12.sp)
                                    TextButton(onClick={
                                        val link=latestRelease.optString("html_url")
                                        if(link.startsWith("https://github.com/")) {
                                            val intent=android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(link))
                                            this@MainActivity.startActivity(intent)
                                        }
                                    }) { Text("OPEN LATEST RELEASE",color=blue) }
                                }
                                Text("RELEASE HISTORY & ANNOUNCEMENTS",color=blue,fontSize=11.sp)
                                creatorReleases.drop(1).forEach { release ->
                                    Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(8.dp)).padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                        Text(release.optString("name").ifBlank{release.optString("tag_name")},color=Color.White,fontSize=12.sp)
                                        Text(release.optString("tag_name")+" • "+release.optString("published_at"),color=muted,fontSize=10.sp)
                                        Text(release.optString("body").take(350),color=muted,fontSize=11.sp)
                                    }
                                }
                                Text("GITHUB ACTIONS STATUS",color=blue,fontSize=11.sp)
                                if(creatorWorkflowRuns.isEmpty()) Text("No workflow runs loaded. Refresh to check.",color=muted,fontSize=12.sp)
                                creatorWorkflowRuns.forEach { run ->
                                    Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(8.dp)).padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                        Text(run.optString("name"),color=Color.White,fontSize=12.sp)
                                        Text(run.optString("status")+" • "+run.optString("conclusion").ifBlank{"not finished"}+" • "+run.optString("head_branch"),color=muted,fontSize=10.sp)
                                        TextButton(onClick={
                                            val link=run.optString("html_url")
                                            if(link.startsWith("https://github.com/")) this@MainActivity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(link)))
                                        }) { Text("OPEN WORKFLOW",color=blue,fontSize=10.sp) }
                                    }
                                }
                            }
                            if(staffIsCreator && staffDashboardTab=="SYSTEM") {
                                Text("SYSTEM & PLATFORM DIAGNOSTICS",color=blue,fontSize=11.sp)
                                Text("Read-only checks for the configured API endpoint and GitHub public API. These checks do not expose secrets or change server settings.",color=muted,fontSize=11.sp)
                                Text("APP VERSION",color=blue,fontSize=10.sp)
                                Text("FED-MINAL • v0.2.0 development build",color=Color.White,fontSize=13.sp)
                                Text("BACKEND API",color=blue,fontSize=10.sp)
                                Text(systemBackendStatus,color=Color.White,fontSize=12.sp)
                                Text("DATABASE CONNECTIVITY",color=blue,fontSize=10.sp)
                                Text(systemDatabaseStatus,color=Color.White,fontSize=12.sp)
                                Text("GITHUB API",color=blue,fontSize=10.sp)
                                Text(systemGitHubStatus,color=Color.White,fontSize=12.sp)
                                Text("LAST CHECK",color=blue,fontSize=10.sp)
                                Text(systemDiagnosticCheckedAt.ifBlank{"Not checked yet"},color=muted,fontSize=11.sp)
                                TextButton(onClick={
                                    if(accountBusy) return@TextButton
                                    accountBusy=true
                                    systemDiagnosticMessage="Running connectivity checks..."
                                    scope.launch {
                                        val checked=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.US).format(java.util.Date())
                                        try {
                                            if(accountBaseUrl.isBlank()) {
                                                systemBackendStatus="NOT CONFIGURED — set the HTTPS backend URL in Settings → Account."
                                            } else {
                                                try {
                                                    val health=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/health","GET")}
                                                    systemBackendStatus=if(health.optBoolean("ok")) "ONLINE — "+health.optString("service","API responded") else "UNEXPECTED RESPONSE"
                                                    systemDatabaseStatus=if(health.optString("database")=="connected") "CONNECTED — D1 query succeeded." else "NOT VERIFIED — API did not confirm database connectivity."
                                                } catch(e:Exception) {
                                                    systemBackendStatus="UNAVAILABLE — "+(e.message ?: "Health check failed.")
                                                    systemDatabaseStatus="UNAVAILABLE — database connectivity could not be confirmed."
                                                }
                                            }
                                            try {
                                                val github=withContext(Dispatchers.IO){apiGet("/repos/FEDIBETI/FED-MINAL")}
                                                systemGitHubStatus=if(!github.isNullOrBlank() && runCatching{JSONObject(github).optString("full_name")=="FEDIBETI/FED-MINAL"}.getOrDefault(false)) "ONLINE — repository API responded." else "UNAVAILABLE — unexpected response."
                                            } catch(e:Exception) {
                                                systemGitHubStatus="UNAVAILABLE — "+(e.message ?: "GitHub API check failed.")
                                            }
                                            systemDiagnosticCheckedAt=checked
                                            systemDiagnosticMessage="Diagnostics complete. The health check confirms API availability and a basic D1 query; it does not validate every table, migration, or OAuth configuration."
                                        } finally {
                                            accountBusy=false
                                        }
                                    }
                                },enabled=!accountBusy) { Text(if(accountBusy) "CHECKING..." else "RUN DIAGNOSTICS",color=blue) }
                                Text(systemDiagnosticMessage,color=muted,fontSize=11.sp)
                                HorizontalDivider(color=Color(0xFF23344A))
                                Text("CONFIGURATION NOTES",color=blue,fontSize=10.sp)
                                Text("• Backend health runs a simple SELECT 1 query against D1, confirming basic database connectivity; it does not verify every table or migration.\n• GitHub status checks public repository API access only.\n• Cloudflare secrets, OAuth credentials, database IDs and tokens are never displayed here.\n• Maintenance mode and live configuration editing are not available yet.",color=muted,fontSize=11.sp)
                            }
                            if(staffIsCreator && staffDashboardTab=="STAFF") {
                                Text("STAFF & PERMISSIONS",color=blue,fontSize=11.sp)
                                Text("Only the verified Creator can view this directory and change staff roles. Role changes are available in the Users tab and are recorded in the audit log.",color=muted,fontSize=11.sp)
                                TextButton(onClick={
                                    if(accountBusy) return@TextButton
                                    accountBusy=true
                                    scope.launch {
                                        try {
                                            val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/staff","GET",token=accountToken)}
                                            val array=result.optJSONArray("staff")
                                            creatorStaff=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                            creatorMessage="Staff directory refreshed."
                                        } catch(e:Exception) { creatorMessage=e.message ?: "Could not load staff directory." }
                                        finally { accountBusy=false }
                                    }
                                }) { Text("REFRESH STAFF DIRECTORY",color=blue) }
                                if(creatorStaff.isEmpty()) Text("No administrators or moderators assigned.",color=muted,fontSize=12.sp)
                                creatorStaff.forEach { member ->
                                    Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                        Text(member.optString("username"),color=Color.White,fontSize=13.sp)
                                        Text(member.optString("role").uppercase()+" • "+member.optString("status"),color=blue,fontSize=11.sp)
                                        Text("GitHub: "+member.optString("github_login").ifBlank{"Not linked"},color=muted,fontSize=10.sp)
                                        Text("Account ID: "+member.optString("id"),color=muted,fontSize=10.sp)
                                    }
                                }
                            }
                            if(staffIsCreator && staffDashboardTab=="SECURITY") {
                                Text("ACTIVE SESSIONS",color=blue,fontSize=11.sp)
                                Text("Review signed-in sessions and revoke all active sessions for a selected non-Creator account. No raw IP addresses or device fingerprints are collected here.",color=muted,fontSize=11.sp)
                                OutlinedTextField(value=creatorReason,onValueChange={creatorReason=it},modifier=Modifier.fillMaxWidth(),label={Text("Security action reason")},placeholder={Text("At least 10 characters required")})
                                TextButton(onClick={
                                    if(accountBusy) return@TextButton
                                    accountBusy=true
                                    scope.launch {
                                        try {
                                            val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/sessions","GET",token=accountToken)}
                                            val array=result.optJSONArray("sessions")
                                            creatorSessions=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                            creatorMessage="Active sessions refreshed."
                                        } catch(e:Exception) { creatorMessage=e.message ?: "Could not load sessions." }
                                        finally { accountBusy=false }
                                    }
                                }) { Text("REFRESH SESSIONS",color=blue) }
                                if(creatorSessions.isEmpty()) Text("No active sessions listed.",color=muted,fontSize=12.sp)
                                creatorSessions.forEach { session ->
                                    Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                        Text(session.optString("username")+" • "+session.optString("role"),color=Color.White,fontSize=13.sp)
                                        Text("Created: "+session.optLong("created_at").let{java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.US).format(java.util.Date(it*1000))},color=muted,fontSize=10.sp)
                                        Text("Expires: "+session.optLong("expires_at").let{java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.US).format(java.util.Date(it*1000))},color=muted,fontSize=10.sp)
                                        TextButton(onClick={
                                            if(accountBusy) return@TextButton
                                            if(creatorReason.trim().length<10) { creatorMessage="Enter a reason of at least 10 characters."; return@TextButton }
                                            accountBusy=true
                                            scope.launch {
                                                try {
                                                    val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/session/revoke","POST",JSONObject().put("userId",session.optString("user_id")).put("reason",creatorReason.trim()),accountToken)}
                                                    creatorSessions=creatorSessions.filterNot{it.optString("user_id")==session.optString("user_id")}
                                                    creatorMessage="Revoked "+result.optInt("revokedCount")+" active session(s) for "+session.optString("username")+"."
                                                } catch(e:Exception) { creatorMessage=e.message ?: "Could not revoke sessions." }
                                                finally { accountBusy=false }
                                            }
                                        }) { Text("REVOKE ALL USER SESSIONS",color=Color(0xFFFFB86B),fontSize=10.sp) }
                                    }
                                }
                            }
                            if(staffIsCreator && staffDashboardTab=="NETWORKS") {
                                HorizontalDivider(color=Color(0xFF23344A))
                                Text("NETWORK RESTRICTIONS",color=blue,fontSize=11.sp)
                                Text("Only hashed network identifiers are stored or used. A restriction can also affect other people sharing that Wi-Fi, mobile carrier, workplace, school, or VPN connection. Restrictions expire automatically within 30 days.",color=muted,fontSize=11.sp)
                                TextButton(onClick={
                                    if(accountBusy) return@TextButton
                                    accountBusy=true
                                    scope.launch {
                                        try {
                                            val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/networks","GET",token=accountToken)}
                                            val array=result.optJSONArray("restrictions")
                                            creatorNetworks=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                            creatorMessage="Network restrictions refreshed."
                                        } catch(e:Exception) { creatorMessage=e.message ?: "Could not load network restrictions." }
                                        finally { accountBusy=false }
                                    }
                                }) { Text("REFRESH RESTRICTIONS",color=blue) }
                                if(creatorNetworks.isEmpty()) Text("No active network restrictions.",color=muted,fontSize=12.sp)
                                creatorNetworks.forEach { restriction ->
                                    Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                        Text("Target: "+restriction.optString("username"),color=Color.White,fontSize=13.sp)
                                        Text(restriction.optString("reason"),color=muted,fontSize=11.sp)
                                        Text("Expires: "+restriction.optLong("expires_at").let{if(it>0) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.US).format(java.util.Date(it*1000)) else "Unknown"},color=muted,fontSize=10.sp)
                                        TextButton(onClick={
                                            if(accountBusy) return@TextButton
                                            if(creatorReason.trim().length<5) { creatorMessage="Enter a revocation reason (at least 5 characters) in the Moderation reason field."; return@TextButton }
                                            accountBusy=true
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/network/revoke","POST",JSONObject().put("restrictionId",restriction.optString("id")).put("reason",creatorReason.trim()),accountToken)}
                                                    creatorNetworks=creatorNetworks.filterNot{it.optString("id")==restriction.optString("id")}
                                                    creatorMessage="Network restriction revoked."
                                                } catch(e:Exception) { creatorMessage=e.message ?: "Could not revoke restriction." }
                                                finally { accountBusy=false }
                                            }
                                        }) { Text("REVOKE",color=blue,fontSize=10.sp) }
                                    }
                                }
                            }
                            if(staffCanManageUsers && staffDashboardTab=="USERS") {
                            Text("USER MANAGEMENT",color=blue,fontSize=11.sp)
                            OutlinedTextField(value=creatorSearch,onValueChange={creatorSearch=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Search username, account ID, or GitHub login")})
                            Button(onClick={
                                if(accountBusy) return@Button
                                accountBusy=true
                                scope.launch {
                                    try {
                                        val q=java.net.URLEncoder.encode(creatorSearch,"UTF-8")
                                        val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/users?q="+q,"GET",token=accountToken)}
                                        val array=result.optJSONArray("users")
                                        creatorUsers=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                        creatorMessage="User list refreshed."
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Search failed." }
                                    finally { accountBusy=false }
                                }
                            },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("SEARCH USERS") }
                            OutlinedTextField(value=creatorReason,onValueChange={creatorReason=it},modifier=Modifier.fillMaxWidth(),label={Text("Moderation reason")},placeholder={Text("Required for status changes")})
                            Text(creatorUsers.size.toString()+" user result(s)",color=muted,fontSize=11.sp)
                            if(creatorUsers.isEmpty()) {
                                Text(if(creatorSearch.isBlank()) "No users loaded yet. Search to load accounts." else "No users matched that search.",color=muted,fontSize=12.sp)
                            }
                            creatorUsers.forEach { user ->
                                Column(Modifier.fillMaxWidth().background(panel,RoundedCornerShape(10.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text(user.optString("username"),color=Color.White,fontSize=14.sp)
                                    Text(user.optString("role")+" • "+user.optString("status")+" • "+user.optString("github_login"),color=muted,fontSize=11.sp)
                                    Text("Account ID: "+user.optString("id"),color=muted,fontSize=10.sp)
                                    if(staffIsCreator && user.optString("role")!="creator") {
                                        TextButton(onClick={networkTargetUser=user;networkDurationHours="24";showNetworkConfirm=true}) { Text("RESTRICT NETWORK",color=Color(0xFFFFB86B),fontSize=10.sp) }
                                    }
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                        if(staffIsCreator) listOf("user","moderator","admin").forEach { role ->
                                            TextButton(onClick={
                                                if(accountBusy) return@TextButton
                                                if(creatorReason.trim().length<5) { creatorMessage="Enter a reason (at least 5 characters) first."; return@TextButton }
                                                accountBusy=true
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/user/role","POST",JSONObject().put("userId",user.optString("id")).put("role",role).put("reason",creatorReason.trim()),accountToken)}
                                                        creatorMessage=user.optString("username")+" role changed to "+role+". Their sessions were revoked."
                                                        val refreshed=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/users?q="+java.net.URLEncoder.encode(creatorSearch,"UTF-8"),"GET",token=accountToken)}
                                                        val array=refreshed.optJSONArray("users")
                                                        creatorUsers=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                                    } catch(e:Exception) { creatorMessage=e.message ?: "Role change failed." }
                                                    finally { accountBusy=false }
                                                }
                                            }) { Text(role.uppercase(),color=if(role=="admin") Color(0xFFFFB86B) else blue,fontSize=9.sp) }
                                        }
                                    }
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                        listOf("suspended","banned","active").forEach { status ->
                                            TextButton(onClick={
                                                if(accountBusy) return@TextButton
                                                if(creatorReason.trim().isBlank()) { creatorMessage="Enter a reason first."; return@TextButton }
                                                accountBusy=true
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/user/status","POST",JSONObject().put("userId",user.optString("id")).put("status",status).put("reason",creatorReason.trim()),accountToken)}
                                                        creatorMessage=user.optString("username")+" updated to "+status+"."
                                                        val refreshed=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/users?q="+java.net.URLEncoder.encode(creatorSearch,"UTF-8"),"GET",token=accountToken)}
                                                        val array=refreshed.optJSONArray("users")
                                                        creatorUsers=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                                        creatorStats=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/overview","GET",token=accountToken)}
                                                    } catch(e:Exception) { creatorMessage=e.message ?: "Moderation action failed." }
                                                    finally { accountBusy=false }
                                                }
                                            }) { Text(status.uppercase(),color=if(status=="banned") Color(0xFFFF6B6B) else blue,fontSize=10.sp) }
                                        }
                                    }
                                }
                            }
                            }
                            if(accountBusy) LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=blue)
                            Text(creatorMessage,color=muted,fontSize=12.sp)
                            Text("The backend checks every status change and records it in the audit log. Creator accounts are protected.",color=muted,fontSize=11.sp)
                        }
                    }
                }
                if(pendingLargeDownload!=null) {
                    val pending=pendingLargeDownload!!
                    AlertDialog(
                        onDismissRequest={pendingLargeDownload=null},
                        title={Text("Large download",color=Color.White)},
                        text={Text("This download file is over 1 GB. Do you still want to download it?\\n\\n"+pending.asset.name+"\\nSize: "+formatBytes(pending.asset.size)+"\\nRepository: "+pending.repository,color=muted)},
                        confirmButton={TextButton(onClick={
                            pendingLargeDownload=null
                            val records=readDownloads(prefs.getString("downloads","[]")!!)
                            val existing=records.firstOrNull{it.name.equals(pending.asset.name,true)&&it.status in setOf("Queued","Downloading")}
                            if(existing!=null) append("A download for "+pending.asset.name+" is already active. Check /downloads.")
                            else beginDownload(pending.repository,pending.asset)
                        }){Text("DOWNLOAD",color=blue)}},
                        dismissButton={TextButton(onClick={pendingLargeDownload=null}){Text("CANCEL",color=muted)}}
                    )
                }
                if(showNetworkConfirm && networkTargetUser!=null) {
                    AlertDialog(
                        onDismissRequest={showNetworkConfirm=false;networkTargetUser=null},
                        title={Text("Restrict this network?",color=Color.White)},
                        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text("This uses the account's most recently observed network. Other people sharing the same Wi-Fi, mobile carrier, school, workplace, or VPN may also be affected. Raw IP addresses are not shown.",color=muted,fontSize=12.sp)
                            Text("Target: "+networkTargetUser?.optString("username").orEmpty(),color=Color.White,fontSize=12.sp)
                            OutlinedTextField(value=networkDurationHours,onValueChange={networkDurationHours=it.filter{ch->ch.isDigit()}.take(3)},singleLine=true,label={Text("Duration in hours (1–720)")})
                            Text("Enter a reason of at least 10 characters in the Moderation reason field before confirming.",color=muted,fontSize=11.sp)
                        }},
                        confirmButton={TextButton(onClick={
                            val duration=networkDurationHours.toIntOrNull()
                            if(creatorReason.trim().length<10) creatorMessage="Enter a network restriction reason of at least 10 characters first."
                            else if(duration==null || duration !in 1..720) creatorMessage="Duration must be between 1 and 720 hours."
                            else if(accountBusy) creatorMessage="Please wait for the current request."
                            else {
                                val target=networkTargetUser
                                accountBusy=true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/network/restrict","POST",JSONObject().put("userId",target?.optString("id")).put("reason",creatorReason.trim()).put("durationHours",duration).put("confirmSharedNetworkImpact",true),accountToken)}
                                        val refreshed=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/networks","GET",token=accountToken)}
                                        val array=refreshed.optJSONArray("restrictions")
                                        creatorNetworks=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                        creatorMessage="Temporary network restriction created. It expires automatically."
                                        showNetworkConfirm=false
                                        networkTargetUser=null
                                    } catch(e:Exception) { creatorMessage=e.message ?: "Could not create network restriction." }
                                    finally { accountBusy=false }
                                }
                            }
                        }) { Text("CONFIRM RESTRICTION",color=Color(0xFFFFB86B)) }},
                        dismissButton={TextButton(onClick={showNetworkConfirm=false;networkTargetUser=null}){Text("CANCEL",color=blue)}}
                    )
                }
                if(showAccount) {
                    Dialog(onDismissRequest={showAccount=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("FED-MINAL ACCOUNT",color=Color.White,fontSize=20.sp,fontFamily=FontFamily.Monospace)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick={showAccount=false}) { Text("CLOSE",color=blue) }
                            }
                            Text("BACKEND URL",color=blue,fontSize=11.sp)
                            OutlinedTextField(value=accountBaseUrl,onValueChange={accountBaseUrl=it},modifier=Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("https://your-worker.workers.dev")},label={Text("API base URL")})
                            OutlinedButton(onClick={
                                val clean=accountBaseUrl.trim().trimEnd('/')
                                val uri=runCatching { Uri.parse(clean) }.getOrNull()
                                if(uri==null || !uri.scheme.equals("https",true) || uri.host.isNullOrBlank() || uri.userInfo!=null || !uri.path.isNullOrBlank() && uri.path!="/") {
                                    accountMessage="Enter a valid HTTPS backend URL."
                                } else {
                                    accountBaseUrl=clean
                                    prefs.edit().putString("account_api_url",clean).apply()
                                    accountMessage="Backend URL saved on this device."
                                }
                            },modifier=Modifier.fillMaxWidth()) { Text("SAVE BACKEND URL") }
                            HorizontalDivider(color=Color(0xFF23344A))
                            if(accountToken.isBlank()) {
                                Text("SIGN IN OR REGISTER",color=blue,fontSize=11.sp)
                                OutlinedTextField(value=accountUsername,onValueChange={accountUsername=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Username")},placeholder={Text("3–24 letters, numbers or _")})
                                OutlinedTextField(value=accountPassword,onValueChange={accountPassword=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Password")},visualTransformation=PasswordVisualTransformation())
                                OutlinedTextField(value=accountConfirmPassword,onValueChange={accountConfirmPassword=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Confirm password")},visualTransformation=PasswordVisualTransformation())
                                Text("Password policy: 12–128 characters. Keep it private. Both password fields must match when registering.",color=muted,fontSize=11.sp)
                                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                    Button(onClick={
                                        if(accountBusy) return@Button
                                        accountBusy=true
                                        scope.launch {
                                            try {
                                                val response=withContext(Dispatchers.IO) {
                                                    accountRequest(accountBaseUrl,"/auth/login","POST",JSONObject().put("username",accountUsername).put("password",accountPassword).put("confirmPassword",accountConfirmPassword))
                                                }
                                                accountToken=response.optString("token")
                                                if(accountToken.isBlank()) throw IllegalStateException("The server did not return a session.")
                                                securePrefs.edit().putString("account_token",accountToken).apply()
                                                accountInfo=response.optJSONObject("user")
                                                accountPassword=""
                                                accountMessage="Signed in successfully."
                                            } catch(e:Exception) { accountMessage=e.message ?: "Sign-in failed." }
                                            finally { accountBusy=false }
                                        }
                                    },enabled=!accountBusy,modifier=Modifier.weight(1f)) { Text("LOG IN") }
                                    OutlinedButton(onClick={
                                        if(accountBusy) return@OutlinedButton
                                        accountBusy=true
                                        scope.launch {
                                            try {
                                                val response=withContext(Dispatchers.IO) {
                                                    accountRequest(accountBaseUrl,"/auth/register","POST",JSONObject().apply { registrationPayload(accountUsername,accountPassword,accountConfirmPassword).forEach { (key,value) -> put(key,value) } })
                                                }
                                                accountToken=response.optString("token")
                                                if(accountToken.isBlank()) throw IllegalStateException("The server did not return a session.")
                                                securePrefs.edit().putString("account_token",accountToken).apply()
                                                accountInfo=response.optJSONObject("user")
                                                accountPassword=""
                                                accountConfirmPassword=""
                                                accountMessage="Account created and signed in."
                                            } catch(e:Exception) { accountMessage=e.message ?: "Registration failed." }
                                            finally { accountBusy=false }
                                        }
                                    },enabled=!accountBusy,modifier=Modifier.weight(1f)) { Text("REGISTER") }
                                }
                                OutlinedButton(onClick={startGitHubAuth("login")},enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("CONTINUE WITH GITHUB") }
                            } else {
                                Text("SIGNED-IN ACCOUNT",color=blue,fontSize=11.sp)
                                Text("Username: "+(accountInfo?.optString("username")?.takeIf{!it.isNullOrBlank()} ?: "Refresh to load"),color=Color.White,fontSize=14.sp)
                                Text("Role: "+(accountInfo?.optString("role")?.takeIf{!it.isNullOrBlank()} ?: "Unknown"),color=muted,fontSize=12.sp)
                                Text("Status: "+(accountInfo?.optString("status")?.takeIf{!it.isNullOrBlank()} ?: "Unknown"),color=muted,fontSize=12.sp)
                                val linkedGitHub=accountInfo?.optString("github_login").orEmpty()
                                if(linkedGitHub.isBlank() || linkedGitHub=="null") {
                                    OutlinedButton(onClick={startGitHubAuth("link")},enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("LINK GITHUB ACCOUNT") }
                                } else {
                                    Text("GitHub: @"+linkedGitHub,color=muted,fontSize=12.sp)
                                    OutlinedButton(onClick={
                                        if(accountBusy) return@OutlinedButton
                                        accountBusy=true
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/auth/github/unlink","POST",JSONObject(),accountToken)}
                                                accountInfo=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=accountToken)}
                                                accountMessage="GitHub account unlinked. Your password login remains available."
                                            } catch(e:Exception) { accountMessage=e.message ?: "Could not unlink GitHub." }
                                            finally { accountBusy=false }
                                        }
                                    },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("UNLINK GITHUB ACCOUNT") }
                                }
                                if(accountInfo?.optString("role") in listOf("creator","admin","moderator")) {
                                    Button(onClick={
                                        staffDashboardTab=if(accountInfo?.optString("role")=="moderator") "REPORTS" else "OVERVIEW"
                                        showCreatorDashboard=true
                                        accountBusy=true
                                        scope.launch {
                                            try {
                                                val role=accountInfo?.optString("role").orEmpty()
                                                if(role!="moderator") {
                                                    creatorStats=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/overview","GET",token=accountToken)}
                                                    val audit=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/audit","GET",token=accountToken)}
                                                    val auditArray=audit.optJSONArray("events")
                                                    creatorAudit=if(auditArray==null) emptyList() else (0 until auditArray.length()).mapNotNull{auditArray.optJSONObject(it)}
                                                }
                                                if(role=="creator" || role=="admin") {
                                                    val result=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/users","GET",token=accountToken)}
                                                    val array=result.optJSONArray("users")
                                                    creatorUsers=if(array==null) emptyList() else (0 until array.length()).mapNotNull{array.optJSONObject(it)}
                                                }
                                                val reports=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/reports?status=open","GET",token=accountToken)}
                                                val reportArray=reports.optJSONArray("reports")
                                                creatorReports=if(reportArray==null) emptyList() else (0 until reportArray.length()).mapNotNull{reportArray.optJSONObject(it)}
                                                if(role=="creator") {
                                                    val appeals=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/appeals?status=open","GET",token=accountToken)}
                                                    val appealArray=appeals.optJSONArray("appeals")
                                                    creatorAppeals=if(appealArray==null) emptyList() else (0 until appealArray.length()).mapNotNull{appealArray.optJSONObject(it)}
                                                    val networks=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/networks","GET",token=accountToken)}
                                                    val networkArray=networks.optJSONArray("restrictions")
                                                    creatorNetworks=if(networkArray==null) emptyList() else (0 until networkArray.length()).mapNotNull{networkArray.optJSONObject(it)}
                                                    val sessions=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/creator/sessions","GET",token=accountToken)}
                                                    val sessionArray=sessions.optJSONArray("sessions")
                                                    creatorSessions=if(sessionArray==null) emptyList() else (0 until sessionArray.length()).mapNotNull{sessionArray.optJSONObject(it)}
                                                }
                                                creatorMessage=role.uppercase()+" staff data loaded."
                                            } catch(e:Exception) { creatorMessage=e.message ?: "Could not load Creator data." }
                                            finally { accountBusy=false }
                                        }
                                    },modifier=Modifier.fillMaxWidth()) { Text("OPEN STAFF DASHBOARD") }
                                }
                                OutlinedButton(onClick={
                                    showAccount=false
                                    submissionMessage=""
                                    showReportForm=true
                                },modifier=Modifier.fillMaxWidth()) { Text("REPORT AN ACCOUNT") }
                                Button(onClick={
                                    if(accountBusy) return@Button
                                    accountBusy=true
                                    scope.launch {
                                        try {
                                            accountInfo=withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/account","GET",token=accountToken)}
                                            accountMessage="Account information refreshed."
                                        } catch(e:Exception) { accountMessage=e.message ?: "Could not load account." }
                                        finally { accountBusy=false }
                                    }
                                },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("REFRESH ACCOUNT") }
                                OutlinedButton(onClick={
                                    if(accountBusy) return@OutlinedButton
                                    accountBusy=true
                                    scope.launch {
                                        try { withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/auth/logout","POST",token=accountToken)} }
                                        catch(_:Exception) { }
                                        accountToken=""
                                        accountInfo=null
                                        securePrefs.edit().remove("account_token").apply()
                                        accountMessage="Signed out on this device."
                                        accountBusy=false
                                    }
                                },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text("LOG OUT") }
                            }
                            OutlinedButton(onClick={
                                showAccount=false
                                submissionMessage=""
                                showAppealForm=true
                            },modifier=Modifier.fillMaxWidth()) { Text("SUBMIT ACCOUNT APPEAL") }
                            if(accountBusy) LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=blue)
                            Text(accountMessage,color=muted,fontSize=12.sp)
                            Text("Online accounts are unavailable until the FED-MINAL backend is deployed and its HTTPS URL is configured here.",color=muted,fontSize=11.sp)
                        }
                    }
                }
                if(showReportForm) {
                    Dialog(onDismissRequest={showReportForm=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text("REPORT AN ACCOUNT",color=Color.White,fontSize=20.sp,fontFamily=FontFamily.Monospace)
                            Text("Reports are reviewed by the FED-MINAL moderation team. Submit only accurate, relevant information.",color=muted,fontSize=12.sp)
                            OutlinedTextField(value=reportTargetUsername,onValueChange={reportTargetUsername=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Account username")})
                            OutlinedTextField(value=reportCategory,onValueChange={reportCategory=it.lowercase()},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Category")},placeholder={Text("harassment, spam, impersonation, security, other")})
                            OutlinedTextField(value=reportDescription,onValueChange={reportDescription=it.take(2000)},modifier=Modifier.fillMaxWidth(),minLines=4,label={Text("What happened?")},placeholder={Text("Provide at least 20 characters of relevant detail.")})
                            Button(onClick={
                                if(accountBusy) return@Button
                                if(accountBaseUrl.isBlank() || accountToken.isBlank()) { submissionMessage="Sign in and configure the backend URL first."; return@Button }
                                if(reportTargetUsername.isBlank() || reportDescription.trim().length<20) { submissionMessage="Enter a username and at least 20 characters of detail."; return@Button }
                                accountBusy=true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/reports","POST",JSONObject().put("targetUsername",reportTargetUsername.trim()).put("category",reportCategory.trim()).put("description",reportDescription.trim()),accountToken)}
                                        submissionMessage="Report submitted. The moderation team can now review it."
                                        reportTargetUsername=""
                                        reportDescription=""
                                    } catch(e:Exception) { submissionMessage=e.message ?: "Could not submit report." }
                                    finally { accountBusy=false }
                                }
                            },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text(if(accountBusy) "SUBMITTING..." else "SUBMIT REPORT") }
                            Text(submissionMessage,color=muted,fontSize=12.sp)
                            TextButton(onClick={showReportForm=false}) { Text("CLOSE",color=blue) }
                        }
                    }
                }
                if(showAppealForm) {
                    Dialog(onDismissRequest={showAppealForm=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text("ACCOUNT APPEAL",color=Color.White,fontSize=20.sp,fontFamily=FontFamily.Monospace)
                            Text("For suspended or banned username-and-password accounts. Your credentials are verified by the server and are not displayed in the appeal.",color=muted,fontSize=12.sp)
                            OutlinedTextField(value=appealUsername,onValueChange={appealUsername=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Account username")})
                            OutlinedTextField(value=appealPassword,onValueChange={appealPassword=it},modifier=Modifier.fillMaxWidth(),singleLine=true,label={Text("Account password")},visualTransformation=PasswordVisualTransformation())
                            OutlinedTextField(value=appealMessage,onValueChange={appealMessage=it.take(2000)},modifier=Modifier.fillMaxWidth(),minLines=4,label={Text("Why should the decision be reviewed?")},placeholder={Text("Provide at least 30 characters.")})
                            Button(onClick={
                                if(accountBusy) return@Button
                                if(accountBaseUrl.isBlank()) { submissionMessage="Configure the backend URL first."; return@Button }
                                if(appealUsername.isBlank() || appealPassword.length<12 || appealMessage.trim().length<30) { submissionMessage="Enter your username, password, and at least 30 characters explaining your appeal."; return@Button }
                                accountBusy=true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO){accountRequest(accountBaseUrl,"/appeals","POST",JSONObject().put("username",appealUsername.trim()).put("password",appealPassword).put("message",appealMessage.trim()))}
                                        submissionMessage="Appeal submitted for review."
                                        appealPassword=""
                                        appealMessage=""
                                    } catch(e:Exception) { submissionMessage=e.message ?: "Could not submit appeal." }
                                    finally { accountBusy=false }
                                }
                            },enabled=!accountBusy,modifier=Modifier.fillMaxWidth()) { Text(if(accountBusy) "SUBMITTING..." else "SUBMIT APPEAL") }
                            Text(submissionMessage,color=muted,fontSize=12.sp)
                            TextButton(onClick={showAppealForm=false}) { Text("CLOSE",color=blue) }
                        }
                    }
                }
                selectedProject?.let { project ->
                    Dialog(onDismissRequest={selectedProject=null},properties=DialogProperties(usePlatformDefaultWidth=false)) {
                        Column(Modifier.fillMaxSize().padding(14.dp).background(bg,RoundedCornerShape(20.dp)).padding(22.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                            Text("PROJECT DETAILS",color=blue,fontSize=11.sp,letterSpacing=2.sp)
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                AsyncImage(model=project.icon,contentDescription=project.name+" icon",modifier=Modifier.size(54.dp).background(panel,CircleShape))
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(project.name,color=Color.White,fontSize=21.sp)
                                    Text(project.fullName,color=muted,fontSize=12.sp)
                                }
                            }
                            HorizontalDivider(color=Color(0xFF23344A))
                            Text(project.description.ifBlank{"No repository description provided."},color=Color(0xFFD2DCE8),fontSize=14.sp)
                            Text("★  "+project.stars+" stars",color=blue,fontSize=13.sp)
                            Text("Repository: "+project.url,color=muted,fontSize=11.sp)
                            Text("Downloads are only started through terminal commands. Opening this page does not download anything.",color=muted,fontSize=12.sp)
                            Text("LATEST RELEASE",color=blue,fontSize=11.sp,letterSpacing=1.5.sp)
                            Text(projectReleaseText,color=Color(0xFFD2DCE8),fontSize=12.sp)
                            Spacer(Modifier.weight(1f))
                            Button(onClick={
                                loadingProjectReleases=true
                                scope.launch {
                                    try {
                                        val result=withContext(Dispatchers.IO){fetchReleases(project.fullName)}
                                        projectReleaseText=when(result) {
                                            is ApiResult.Success -> result.value.firstOrNull()?.let{it.tag+" — "+it.title+"\n"+it.date+"\n"+it.notes.ifBlank{"No release notes provided."}} ?: "No published releases for this project."
                                            ApiResult.Missing -> "No published releases for this project."
                                            is ApiResult.Error -> "Could not load releases: "+result.message
                                        }
                                    } catch(e:kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch(e:Exception) {
                                        projectReleaseText="Could not load releases: "+(e.message?: "Network unavailable.")
                                    } finally { loadingProjectReleases=false }
                                }
                            },enabled=!loadingProjectReleases,modifier=Modifier.fillMaxWidth()) {
                                Text(if(loadingProjectReleases) "LOADING..." else "LOAD LATEST RELEASE")
                            }
                            OutlinedButton(onClick={runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(project.url))) }},modifier=Modifier.fillMaxWidth()) { Text("OPEN GITHUB") }
                            TextButton(onClick={selectedProject=null},modifier=Modifier.fillMaxWidth()) { Text("CLOSE",color=blue) }
                        }
                    }
                }
            }
        }
    }
}


internal fun tokenizeTerminalCommand(input: String): List<String>? {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var escaping = false
    var started = false
    for (character in input.trim()) {
        if (escaping) {
            current.append(character)
            escaping = false
            continue
        }
        if (character == '\\' && quote != null) {
            escaping = true
            started = true
            continue
        }
        when {
            quote != null && character == quote -> quote = null
            quote != null -> current.append(character)
            character == '"' || character == '\'' -> { quote = character; started = true }
            character.isWhitespace() -> if (started) {
                tokens.add(current.toString())
                current.setLength(0)
                started = false
            }
            else -> { current.append(character); started = true }
        }
    }
    if (quote != null) return null
    if (escaping) current.append('\\')
    if (started) tokens.add(current.toString())
    return tokens.takeIf { it.isNotEmpty() }
}

private fun accountRequest(base:String,path:String,method:String,body:JSONObject?=null,token:String?=null):JSONObject {
    val clean=base.trim().trimEnd('/')
    val uri=Uri.parse(clean)
    if(!uri.scheme.equals("https",true) || uri.host.isNullOrBlank() || uri.userInfo!=null || !uri.query.isNullOrBlank() || !uri.fragment.isNullOrBlank() || (!uri.path.isNullOrBlank() && uri.path!="/")) {
        throw IllegalStateException("Set a valid HTTPS backend URL in Settings → Account.")
    }
    var connection:HttpURLConnection?=null
    return try {
        val activeConnection=(URL(clean+path).openConnection() as HttpURLConnection)
        connection=activeConnection
        activeConnection.apply {
            requestMethod=method
            connectTimeout=15000
            readTimeout=20000
            instanceFollowRedirects=false
            useCaches=false
            setRequestProperty("Accept","application/json")
            setRequestProperty("Cache-Control","no-store")
            setRequestProperty("User-Agent","FED-MINAL-Android")
            if(!token.isNullOrBlank()) setRequestProperty("Authorization","Bearer "+token)
            if(body!=null) {
                doOutput=true
                setRequestProperty("Content-Type","application/json; charset=utf-8")
            }
        }
        if(body!=null) activeConnection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code=activeConnection.responseCode
        val stream=if(code in 200..299) activeConnection.inputStream else activeConnection.errorStream
        val raw=stream?.bufferedReader()?.use{it.readText()}.orEmpty()
        val result=runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        if(code !in 200..299) throw IllegalStateException(result.optString("error").ifBlank{"Backend returned HTTP "+code+"."})
        result
    } finally { connection?.disconnect() }
}

private fun isSafeGitHubAssetUrl(raw:String):Boolean = try {
    val uri=Uri.parse(raw)
    uri.scheme.equals("https",true) && uri.host.equals("github.com",true)
} catch(_:Exception){false}

internal fun validateInitialDownloadResponse(statusCode:Int) {
    // A fresh transfer did not send a Range header, so a partial response cannot be trusted.
    if(statusCode!=200) throw IllegalStateException("GitHub download returned HTTP "+statusCode+" for a fresh transfer.")
}


internal fun validateInitialDownloadLength(contentLength:String?,expectedSize:Long) {
    if(contentLength==null) return
    val actualLength=contentLength.toLongOrNull()
        ?: throw IllegalStateException("GitHub returned an invalid download length.")
    if(actualLength<0L || (expectedSize>0L && actualLength!=expectedSize)) {
        throw IllegalStateException("GitHub's download length does not match the release asset metadata.")
    }
}

internal fun validateResumeRange(range:String,contentLength:String?,downloaded:Long,expectedSize:Long) {
    val match=Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$").matchEntire(range)
        ?: throw IllegalStateException("Server returned an invalid resume range. The partial file was not added to the final download.")
    val start=match.groupValues[1].toLongOrNull() ?: throw IllegalStateException("Server returned an invalid resume offset.")
    val end=match.groupValues[2].toLongOrNull() ?: throw IllegalStateException("Server returned an invalid resume end.")
    val total=match.groupValues[3].takeIf { it!="*" }?.toLongOrNull()
    if(start!=downloaded || end<start || (total!=null && (total<=end || (expectedSize>0L && total!=expectedSize)))) {
        throw IllegalStateException("Server returned a mismatched resume range or file size. The partial file was not added to the final download.")
    }
    // Avoid overflow when calculating the inclusive Content-Range length.
    val rangeDifference=end-start
    if(rangeDifference==Long.MAX_VALUE) throw IllegalStateException("Server returned an invalid resume range length.")
    val expectedResponseLength=rangeDifference+1L
    if(contentLength!=null) {
        val responseLength=contentLength.toLongOrNull()
        if(responseLength==null || responseLength!=expectedResponseLength) throw IllegalStateException("Server returned an inconsistent resume length. The partial file was not added to the final download.")
    }
}
internal fun sanitizeAssetFileName(name:String):String =
    name.trim().replace(Regex("[\\u0000-\\u001F\\u007F\\\\/:*?\"<>|]"),"_").let { cleaned ->
        val safe=cleaned.take(180).trimEnd('.', ' ')
        safe.takeIf { it.isNotBlank() && it!="." && it!=".." } ?: "download.bin"
    }

internal fun validateSha256Digest(expectedDigest:String,actualDigest:String) {
    if(!expectedDigest.startsWith("sha256:",true)) return
    val expected=expectedDigest.substringAfter(":").trim().lowercase()
    if(!Regex("[0-9a-f]{64}").matches(expected)) throw IllegalStateException("GitHub supplied an invalid SHA-256 digest.")
    if(expected!=actualDigest.trim().lowercase()) throw IllegalStateException("SHA-256 verification failed; file removed.")
}

internal fun validateDownloadProgress(downloaded:Long,expectedSize:Long) {
    if(downloaded<0L || (expectedSize>0L && downloaded>expectedSize)) {
        throw IllegalStateException("Downloaded data exceeded the expected file size.")
    }
}

internal fun validateCompletedDownload(downloaded:Long,expectedSize:Long) {
    if(downloaded<=0L) throw IllegalStateException("The downloaded file was empty.")
    if(expectedSize>0L && downloaded!=expectedSize) {
        throw IllegalStateException("Download ended early: expected "+formatBytes(expectedSize)+", received "+formatBytes(downloaded)+".")
    }
}

private fun downloadAssetToPartial(asset:ReleaseAsset,partial:File,control:DownloadControl,onProgress:(Long,Long)->Unit) {
    var downloaded=if(partial.exists()) partial.length() else 0L
    var lastBytes=downloaded
    var lastTime=System.currentTimeMillis()
    while(true) {
        control.awaitActive()
        // Exclude paused time from the next speed sample after a resume.
        lastBytes=downloaded
        lastTime=System.currentTimeMillis()
        var current=URL(asset.url)
        var redirects=0
        var connection:HttpURLConnection?=null
        try {
            while(true) {
                val host=current.host.lowercase()
                val trusted=host=="github.com" || host=="githubusercontent.com" || host.endsWith(".githubusercontent.com")
                if(!current.protocol.equals("https",true)||!trusted||(current.port!=-1&&current.port!=443)) throw IllegalStateException("Download redirected to an untrusted address.")
                connection=(current.openConnection() as HttpURLConnection).apply {
                    connectTimeout=20000;readTimeout=30000;instanceFollowRedirects=false
                    setRequestProperty("User-Agent","FED-MINAL-Android")
                    if(downloaded>0L) setRequestProperty("Range","bytes="+downloaded+"-")
                }
                val code=connection.responseCode
                if(code in setOf(301,302,303,307,308)) {
                    if(redirects++>=5) throw IllegalStateException("GitHub download exceeded the redirect limit.")
                    val location=connection.getHeaderField("Location")?:throw IllegalStateException("Redirect destination missing.")
                    val next=URL(current,location);connection.disconnect();connection=null;current=next;continue
                }
                if(downloaded>0L && code!=206) throw IllegalStateException("This server does not support safe resume (HTTP Range). Cancel and restart this download.")
                if(downloaded==0L) {
                    validateInitialDownloadResponse(code)
                    validateInitialDownloadLength(connection.getHeaderField("Content-Length"),asset.size)
                }
                if(downloaded>0L) validateResumeRange(connection.getHeaderField("Content-Range").orEmpty(),connection.getHeaderField("Content-Length"),downloaded,asset.size)
                break
            }
            val active=connection?:throw IllegalStateException("Download connection unavailable.")
            active.inputStream.use { input ->
                FileOutputStream(partial,true).use { output ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        if(control.paused || control.cancelled) break
                        val count=input.read(buffer)
                        if(count<0) break
                        output.write(buffer,0,count);downloaded+=count;validateDownloadProgress(downloaded,asset.size)
                        val now=System.currentTimeMillis()
                        if(now-lastTime>=500L) {
                            val speed=((downloaded-lastBytes)*1000L/(now-lastTime)).coerceAtLeast(0L)
                            onProgress(downloaded,speed);lastBytes=downloaded;lastTime=now
                        }
                    }
                    output.fd.sync()
                }
            }
            onProgress(downloaded,0L)
        } finally { connection?.disconnect() }
        if(control.cancelled) throw CancellationException("Download cancelled.")
        if(control.paused) continue
        validateCompletedDownload(downloaded,asset.size)
        return
    }
}

private fun copyVerifiedAssetToTree(context:Context,treeUri:Uri,asset:ReleaseAsset,partial:File):String {
    val resolver=context.contentResolver
    val treeId=DocumentsContract.getTreeDocumentId(treeUri)
    val parent=DocumentsContract.buildDocumentUriUsingTree(treeUri,treeId)
    val safeName=sanitizeAssetFileName(asset.name)
    val extension=safeName.substringAfterLast('.', "").lowercase()
    val mime=when(extension) {
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "jar" -> "application/java-archive"
        "json" -> "application/json"
        "txt","log" -> "text/plain"
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg","jpeg" -> "image/jpeg"
        else -> "application/octet-stream"
    }
    val existing=mutableSetOf<String>()
    resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,treeId),arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { c ->
        val col=c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);if(col>=0) while(c.moveToNext()) existing.add(c.getString(col))
    }
    val dot=safeName.lastIndexOf(".");val base=if(dot>0)safeName.substring(0,dot) else safeName;val ext=if(dot>0)safeName.substring(dot) else ""
    var name=safeName;var suffix=1
    while(name in existing){name=base+" ("+suffix+")"+ext;suffix++}
    val dest=DocumentsContract.createDocument(resolver,parent,mime,name)?:throw IllegalStateException("Could not create the destination file.")
    try {
        resolver.openOutputStream(dest,"w")?.use { out->FileInputStream(partial).use { input->input.copyTo(out) } }?:throw IllegalStateException("Could not write to the selected folder.")
        if(asset.digest.startsWith("sha256:",true)) {
            val digest=MessageDigest.getInstance("SHA-256")
            FileInputStream(partial).use { input->val buf=ByteArray(64*1024);while(true){val n=input.read(buf);if(n<0)break;digest.update(buf,0,n)} }
            val actual=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
            validateSha256Digest(asset.digest,actual)
        }
        if(extension=="apk" || extension=="zip" || extension=="jar") {
            val archive=ZipInputStream(FileInputStream(partial)).use { zip->
                var entries=0
                var hasManifest=false
                val buffer=ByteArray(16*1024)
                while(true) {
                    val entry=zip.nextEntry?:break
                    entries++
                    if(entry.name=="AndroidManifest.xml") hasManifest=true
                    while(zip.read(buffer)!=-1) {}
                    zip.closeEntry()
                }
                entries>0 && (extension!="apk" || hasManifest)
            }
            if(!archive) throw IllegalStateException(if(extension=="apk") "Downloaded file is not a valid APK archive." else "Downloaded file is not a valid ZIP/JAR archive.")
        }
        return name
    } catch(e:Exception) { runCatching{DocumentsContract.deleteDocument(resolver,dest)};throw e }
}
private fun updateDownloadRecord(prefs:android.content.SharedPreferences,id:Long,status:String) {
    val updated=readDownloads(prefs.getString("downloads","[]")!!).map { if(it.id==id) it.copy(status=status) else it }
    prefs.edit().putString("downloads",writeDownloads(updated)).apply()
}

private fun apiGet(path:String):String? {
    var c:HttpURLConnection?=null
    return try {
        c=(URL("https://api.github.com"+path).openConnection() as HttpURLConnection).apply {
            requestMethod="GET";connectTimeout=15000;readTimeout=15000
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            setRequestProperty("User-Agent","FED-MINAL-Android")
        }
        if(c.responseCode==404) null
        else if(c.responseCode==403||c.responseCode==429) throw IllegalStateException("GitHub rate limit reached. Try again later.")
        else if(c.responseCode !in 200..299) throw IllegalStateException("GitHub returned HTTP "+c.responseCode+".")
        else c.inputStream.bufferedReader().use{it.readText()}
    } finally { c?.disconnect() }
}
private fun lookupRepository(reference:String):ApiResult<Project> {
    return try {
        val parts=reference.trim().split("/")
        if(parts.size !in 1..2 || parts.any{!it.matches(Regex("[A-Za-z0-9_.-]{1,100}")) || it=="." || it==".."}) {
            return ApiResult.Error("Invalid repository reference. Use Repository or Creator/Repository.")
        }
        val owner=if(parts.size==2) parts[0] else OWNER
        val repo=if(parts.size==2) parts[1] else parts[0]
        if(repo.lowercase() in excluded) return ApiResult.Error("This repository is excluded.")
        val encodedOwner=java.net.URLEncoder.encode(owner,"UTF-8")
        val encodedRepo=java.net.URLEncoder.encode(repo,"UTF-8")
        val raw=apiGet("/repos/"+encodedOwner+"/"+encodedRepo) ?: return ApiResult.Missing
        val j=JSONObject(raw)
        val fullName=j.optString("full_name")
        val actualParts=fullName.split("/")
        if(actualParts.size!=2 || actualParts.any{it.isBlank()}) return ApiResult.Error("GitHub returned an invalid repository identity.")
        val actualRepo=j.optString("name",repo)
        if(actualRepo.lowercase() in excluded) return ApiResult.Error("This repository is excluded.")
        ApiResult.Success(Project(actualRepo,fullName,j.optString("description"),j.optString("html_url"),j.optJSONObject("owner")?.optString("avatar_url","")?:"",j.optInt("stargazers_count")))
    } catch(e:kotlinx.coroutines.CancellationException) { throw e }
      catch(e:Exception) { ApiResult.Error(e.message?:"Network unavailable.") }
}

private fun resolveRepositoryTarget(target:String,projects:List<Project>):String? {
    val raw=target.trim()
    if(raw.isBlank()) return OWNER+"/"+REPOSITORY
    val fromIndex=raw.lastIndexOf(" from ")
    val name=(if(fromIndex>=0) raw.substring(0,fromIndex) else raw).trim().removeSurrounding("\"").removeSurrounding("'")
    val creator=(if(fromIndex>=0) raw.substring(fromIndex+6) else "").trim().removeSurrounding("\"").removeSurrounding("'")
    if(name.isBlank() && creator.isNotBlank()) return null
    val reference=when {
        creator.isNotBlank() -> creator+"/"+name
        name.contains("/") -> name
        else -> projects.firstOrNull{it.name.equals(name,true)||it.fullName.equals(name,true)}?.fullName ?: OWNER+"/"+name
    }
    val parts=reference.split("/")
    return reference.takeIf { parts.size==2 && parts.all{part->part.matches(Regex("[A-Za-z0-9_.-]{1,100}")) && part!="." && part!=".."} && parts[1].lowercase() !in excluded }
}

private fun fetchReleases(fullName:String=OWNER+"/"+REPOSITORY):ApiResult<List<Release>> = try {
    val raw=apiGet("/repos/"+fullName+"/releases")
    if(raw==null) ApiResult.Missing else {
        val array=JSONArray(raw)
        val result=(0 until array.length()).mapNotNull{i->
            val j=array.optJSONObject(i)?:return@mapNotNull null
            val assets=j.optJSONArray("assets")?:JSONArray()
            val parsed=(0 until assets.length()).mapNotNull{k->
                val a=assets.optJSONObject(k)?:return@mapNotNull null
                ReleaseAsset(a.optString("name"),a.optString("browser_download_url"),a.optLong("size"),a.optInt("download_count"),a.optString("digest",""))
            }
            Release(j.optString("tag_name"),j.optString("name",j.optString("tag_name")),j.optString("published_at").take(10),j.optString("body"),j.optString("html_url"),parsed)
        }
        ApiResult.Success(result)
    }
} catch(e:kotlinx.coroutines.CancellationException) { throw e }
  catch(e:Exception) { ApiResult.Error(e.message?:"Network unavailable.") }

private data class CatalogueBackup(val projects:List<Project>,val skipped:Int)

private fun writeCatalogueBackup(projects:List<Project>):String = JSONObject().apply {
    put("format","FED-MINAL_CATALOGUE_BACKUP")
    put("version",1)
    put("projects",JSONArray(writeProjects(projects)))
}.toString(2)

private fun parseCatalogueBackup(raw:String):ApiResult<CatalogueBackup> {
    return try {
    val root=JSONObject(raw)
    if(root.optString("format")!="FED-MINAL_CATALOGUE_BACKUP") return ApiResult.Missing
    if(root.optInt("version",-1)!=1) return ApiResult.Error("Unsupported backup version.")
    val array=root.optJSONArray("projects") ?: return ApiResult.Error("Backup is missing its projects list.")
    val valid=mutableListOf<Project>()
    var skipped=0
    for(i in 0 until array.length()) {
        val item=array.optJSONObject(i)
        if(item==null) { skipped++; continue }
        val name=item.optString("name").trim()
        val fullName=item.optString("fullName").trim()
        val url=item.optString("url").trim()
        val uri=Uri.parse(url)
        val owner=fullName.substringBefore("/", "")
        val repo=fullName.substringAfter("/", "")
        val allowed=name.isNotBlank() && owner.matches(Regex("[A-Za-z0-9_.-]{1,100}")) &&
            repo.matches(Regex("[A-Za-z0-9_.-]{1,100}")) && owner!="." && owner!=".." && repo!="." && repo!=".." &&
            name.lowercase() !in excluded && repo.lowercase() !in excluded &&
            uri.scheme.equals("https",true) && uri.host.equals("github.com",true) &&
            uri.path.equals("/"+fullName,true) && uri.query==null && uri.fragment==null
        if(!allowed) { skipped++; continue }
        valid.add(Project(name,fullName,item.optString("description"),url,item.optString("icon"),item.optInt("stars").coerceAtLeast(0)))
    }
    val unique=valid.distinctBy{it.fullName.lowercase()}
    skipped+=valid.size-unique.size
    ApiResult.Success(CatalogueBackup(unique,skipped))
    } catch(e:Exception) { ApiResult.Error("Backup JSON is invalid: "+(e.message?: "could not parse file.")) }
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
private fun readHistory(raw:String):List<String> = try {
    val a=JSONArray(raw)
    (0 until a.length()).mapNotNull{a.optString(it).takeIf{v->v.isNotBlank()}}.takeLast(50)
} catch(_:Exception){emptyList()}
private fun writeHistory(items:List<String>):String {
    val a=JSONArray()
    items.forEach{a.put(it)}
    return a.toString()
}
private fun readDownloads(raw:String):List<DownloadRecord> = try {
    val a=JSONArray(raw)
    (0 until a.length()).mapNotNull{i->
        val j=a.optJSONObject(i)?:return@mapNotNull null
        DownloadRecord(j.optString("name"),j.optLong("id",-1L),j.optString("status","Legacy DownloadManager")).takeIf{it.id>=0}
    }
} catch(_:Exception){emptyList()}
private fun writeDownloads(items:List<DownloadRecord>):String {
    val a=JSONArray()
    items.forEach{d->a.put(JSONObject().apply{put("name",d.name);put("id",d.id);put("status",d.status)})}
    return a.toString()
}

internal fun calculateEtaSeconds(totalSize:Long,downloaded:Long,bytesPerSecond:Long):Long {
    if(totalSize<=0L || bytesPerSecond<=0L || downloaded<0L) return -1L
    val remaining=(totalSize-downloaded).coerceAtLeast(0L)
    return remaining/bytesPerSecond + if(remaining%bytesPerSecond==0L) 0L else 1L
}

internal fun formatDuration(totalSeconds:Long):String {
    if(totalSeconds<0L) return "—"
    var remaining=totalSeconds
    val days=remaining/86400L;remaining%=86400L
    val hours=remaining/3600L;remaining%=3600L
    val minutes=remaining/60L;val seconds=remaining%60L
    val parts=mutableListOf<String>()
    if(days>0L) parts.add(days.toString()+"d")
    if(hours>0L && parts.size<2) parts.add(hours.toString()+"h")
    if(minutes>0L && parts.size<2) parts.add(minutes.toString()+"m")
    if(seconds>0L && parts.size<2) parts.add(seconds.toString()+"s")
    if(parts.isEmpty()) parts.add("0s")
    return parts.joinToString(" ")
}

private fun formatBytes(bytes:Long):String = when {
    bytes<1024 -> "$bytes B"
    bytes<1024*1024 -> String.format(java.util.Locale.US,"%.1f KB",bytes/1024.0)
    bytes<1024L*1024L*1024L -> String.format(java.util.Locale.US,"%.1f MB",bytes/(1024.0*1024.0))
    else -> String.format(java.util.Locale.US,"%.2f GB",bytes/(1024.0*1024.0*1024.0))
}