package com.fedibeti.fedminal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

private val Background = Color(0xFF080D16)
private val SurfaceDark = Color(0xFF101A2A)
private val Blue = Color(0xFF36A3FF)
private val Muted = Color(0xFF8B9BB0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("fed_minal", MODE_PRIVATE)
        setContent {
            var apps by remember { mutableStateOf(prefs.getStringSet("apps", emptySet())!!.toSet()) }
            var command by remember { mutableStateOf("") }
            var output by remember { mutableStateOf(listOf("FED-MINAL terminal ready.", "Type /help to see available commands.")) }

            fun execute(raw: String) {
                val input = raw.trim()
                if (input.isEmpty()) return
                val response = when {
                    input.equals("/help", true) ->
                        "Available commands:\n/help  Show commands\n/list apps  List added projects\n/add app \"Repository-Name\"  Add a GitHub project\n/remove app \"Repository-Name\"  Remove a project\n/info  App information"
                    input.equals("/list apps", true) ->
                        if (apps.isEmpty()) "No projects added yet. Use /add app \"Draxzix-Player\"." else "Added projects:\n" + apps.sorted().joinToString("\n")
                    input.equals("/info", true) ->
                        "FED-MINAL 0.1.0\nTerminal-driven GitHub project manager.\nGitHub repository lookup is not connected yet."
                    input.startsWith("/add app ", true) ->
                        "GitHub repository lookup is not implemented yet, so nothing was added. This command will search FEDIBETI's repositories in a later milestone."
                    input.startsWith("/remove app ", true) -> {
                        val name = input.substringAfter("/remove app ", "").trim().trim('"')
                        if (name.isBlank() || name !in apps) "That project is not in your catalogue."
                        else {
                            apps = apps - name
                            prefs.edit().putStringSet("apps", apps).apply()
                            "Removed $name from your catalogue."
                        }
                    }
                    else -> "Unknown command: $input\nType /help for available commands."
                }
                output = (output + "> $input" + response).takeLast(80)
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Blue,
                background = Background,
                surface = SurfaceDark,
                onBackground = Color.White,
                onSurface = Color.White
            )) {
                Column(
                    Modifier.fillMaxSize().background(Background).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("FED-MINAL", color = Color.White, fontSize = 28.sp, fontFamily = FontFamily.Monospace)
                        Text("GITHUB PROJECT TERMINAL", color = Blue, fontSize = 11.sp, letterSpacing = 2.sp)
                    }
                    Text("PROJECT CATALOGUE", color = Muted, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    if (apps.isEmpty()) {
                        Column(
                            Modifier.fillMaxWidth().background(SurfaceDark, RoundedCornerShape(14.dp)).padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("No projects yet", color = Color.White, fontSize = 17.sp)
                            Text("Add a GitHub project using the terminal below.", color = Muted, fontSize = 12.sp)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 180.dp)) {
                            items(apps.sorted()) { name ->
                                Text(name, color = Color.White, modifier = Modifier.fillMaxWidth()
                                    .background(SurfaceDark, RoundedCornerShape(10.dp)).padding(14.dp))
                            }
                        }
                    }
                    Text("TERMINAL", color = Muted, fontSize = 11.sp, letterSpacing = 1.5.sp)
                    Column(
                        Modifier.weight(1f).fillMaxWidth().background(Color(0xFF050910), RoundedCornerShape(14.dp)).padding(14.dp)
                    ) {
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(output) { line ->
                                Text(line, color = if (line.startsWith(">")) Blue else Color(0xFFD2DCE8),
                                    fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
                            }
                        }
                        HorizontalDivider(color = Color(0xFF23344A))
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                            Text("›", color = Blue, fontSize = 20.sp)
                            Spacer(Modifier.width(8.dp))
                            BasicTextField(
                                value = command,
                                onValueChange = { command = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = {
                                    execute(command)
                                    command = ""
                                }),
                                decorationBox = { inner ->
                                    if (command.isEmpty()) Text("Enter command...", color = Muted, fontSize = 13.sp)
                                    inner()
                                }
                            )
                            TextButton(onClick = { execute(command); command = "" }) { Text("RUN", color = Blue) }
                        }
                    }
                    Text("LOCAL PROTOTYPE • GITHUB API NOT CONNECTED", color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
                }
            }
        }
    }
}
