package com.zsz.studyassistant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.zsz.studyassistant.MainViewModel

@Composable
internal fun AiWebToggle(vm: MainViewModel) {
    val s = LocalStrings.current
    SettingsSwitchRow(
        title = s["ai.web.toggle"], description = s["ai.web.description"], checked = vm.webEnabled,
        enabled = !vm.busy && !vm.streamInterrupted, onCheckedChange = vm::updateWebEnabled
    )
    vm.toolProgress?.let {
        Text(s[it], style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
