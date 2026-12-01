package io.nekohasekai.sfa.secure

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.compose.screen.dashboard.DashboardUiState
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnergySheet(status:Status,ui:DashboardUiState,onClose:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var saved by remember{mutableStateOf(EnergyPolicy.mode(context))}
    var selected by remember{mutableStateOf(saved)}
    var saving by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    val battery=remember{EnergyPolicy.battery(context)}
    val power=remember{EnergyPolicy.power(context)}
    val systemSaver=remember{power.isPowerSaveMode}
    val exempt=remember{power.isIgnoringBatteryOptimizations(context.packageName)}
    ModalBottomSheet(onDismissRequest={if(!saving)onClose()},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).verticalScroll(rememberScrollState()).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Battery & Performance",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
            Text("Keep the VPN connected with fewer unnecessary checks.",style=MaterialTheme.typography.bodyMedium)
            EnergyMode.entries.forEach{mode->
                Card(onClick={selected=mode},enabled=!saving,colors=CardDefaults.cardColors(containerColor=if(selected==mode)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)){
                    Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=selected==mode,onClick={selected=mode},enabled=!saving)
                        Column(Modifier.weight(1f)){Text(mode.label,fontWeight=FontWeight.Bold);Text(mode.explanation,style=MaterialTheme.typography.bodySmall)}
                    }
                }
            }
            Text("Estimated next-session test interval: ${EnergyPolicy.interval(context,selected)} min",style=MaterialTheme.typography.bodySmall)
            Button(onClick={
                saving=true
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            EnergyPolicy.save(context,selected)
                            SubscriptionStore(context).reschedule()
                        }
                        saved=selected
                        message=if(status==Status.Started)"Saved. Server-test policy applies on the next VPN connection or reload; no forced disconnect." else "Saved. The next connection will use this mode."
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(e:Exception){message="Could not finish saving or scheduling. Reopen this screen and check your selection."}
                    finally{saving=false}
                }
            },enabled=!saving&&selected!=saved,modifier=Modifier.fillMaxWidth()){Text("Apply")}
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Live VPN statistics",fontWeight=FontWeight.Bold)
            ListItem(headlineContent={Text("Device battery")},trailingContent={Text(battery?.let{"$it%"}?:"Unavailable")})
            ListItem(headlineContent={Text("System power saver")},trailingContent={Text(if(systemSaver)"On" else "Off")})
            ListItem(headlineContent={Text("Android battery optimization")},supportingContent={Text("No exemption is changed automatically.")},trailingContent={Text(if(exempt)"Exempt" else "Managed")})
            ListItem(headlineContent={Text("VPN engine memory")},trailingContent={Text(if(status==Status.Started)ui.memory.ifBlank{"—"} else "—")})
            ListItem(headlineContent={Text("Upload / Download")},trailingContent={Text("${ui.uplinkTotal} / ${ui.downlinkTotal}")})
            ListItem(headlineContent={Text("Active connections")},trailingContent={Text(ui.connectionsCount.toString())})
            Text("Battery percentage is device-wide, not measured VPN power use. Provider-supplied custom routing profiles are not rewritten. Existing Android idle handling remains active.",style=MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(18.dp))
        }
    }
}
