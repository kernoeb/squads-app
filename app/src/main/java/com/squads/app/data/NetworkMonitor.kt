package com.squads.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkMonitor
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        private val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        // A handover may never produce an offline transition. Wait for validation before
        // moving a live socket. An unvalidated network can still use the usual retry path.
        val validatedRoute =
            callbackFlow<Network?> {
                var current: Network? = null
                val callback =
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            current = network
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            capabilities: NetworkCapabilities,
                        ) {
                            if (current == network) {
                                trySend(network.takeIf { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) })
                            }
                        }

                        override fun onLost(network: Network) {
                            if (network == current) {
                                current = null
                                trySend(null)
                            }
                        }
                    }
                connectivityManager.registerDefaultNetworkCallback(callback)
                awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
            }.stateIn(CoroutineScope(Dispatchers.Default), SharingStarted.Eagerly, null)

        val isOnline: StateFlow<Boolean> =
            callbackFlow {
                // Losing one network does not mean offline: Wi-Fi and mobile data are often up together.
                val networks = mutableSetOf<Network>()
                val callback =
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            networks += network
                            trySend(true)
                        }

                        override fun onLost(network: Network) {
                            networks -= network
                            trySend(networks.isNotEmpty())
                        }
                    }
                val request =
                    NetworkRequest
                        .Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                // Sent first, so it cannot overwrite what the callback reports.
                trySend(connectivityManager.activeNetwork != null)
                connectivityManager.registerNetworkCallback(request, callback)

                awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
            }.stateIn(CoroutineScope(Dispatchers.Default), SharingStarted.Eagerly, true)
    }
