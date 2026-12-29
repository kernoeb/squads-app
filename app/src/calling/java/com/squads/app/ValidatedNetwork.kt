package com.squads.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The default network, once Android has checked that it reaches the internet. Calls use it to spot a network change. */
@Singleton
class ValidatedNetwork
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        @Volatile
        var handle: Long? = null
            private set

        init {
            context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities: NetworkCapabilities,
                    ) {
                        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        handle = network.networkHandle.takeIf { validated }
                    }

                    override fun onLost(network: Network) {
                        handle = null
                    }
                },
            )
        }
    }
