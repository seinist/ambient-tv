package com.ambient.tv.notifications

import androidx.lifecycle.ViewModel
import com.ambient.tv.connectivity.NetworkPanelActions
import com.ambient.tv.connectivity.ServerStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class NetworkPanelViewModel @Inject constructor(
    private val actions: NetworkPanelActions,
) : ViewModel() {
    fun wake(server: ServerStatus) = actions.wake(server)
    fun cancel(server: ServerStatus) = actions.cancel(server)
    fun check(server: ServerStatus) = actions.check(server)
    fun checkAll() = actions.checkAll()
    fun connectVpn() = actions.connectVpn()
    fun disconnectVpn() = actions.disconnectVpn()
}
