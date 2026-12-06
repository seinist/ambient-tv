package com.ambient.tv.notifications

import androidx.lifecycle.ViewModel
import com.ambient.tv.connectivity.NetworkPanelActions
import com.ambient.tv.connectivity.ServerStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class NetworkPanelViewModel @Inject constructor(
    private val actions: NetworkPanelActions,
) : ViewModel(), NetworkPanelControls {
    override fun wake(server: ServerStatus) { actions.wake(server) }
    override fun cancel(server: ServerStatus) { actions.cancel(server) }
    override fun check(server: ServerStatus) { actions.check(server) }
    override fun checkAll() { actions.checkAll() }
    override fun connectVpn() { actions.connectVpn() }
    override fun disconnectVpn() { actions.disconnectVpn() }
}
