package com.pcremote.client

import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.RouteInfo
import com.pcremote.client.data.transport.AndroidVpnAccess
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VpnAccessTest {
    private val connectivity = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
    private val access = AndroidVpnAccess(connectivity)

    private fun network(transport: Int, own: String, route: String) {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(transport)
        val (address, length) = route.split('/')
        val link = LinkProperties()
        link.setLinkAddresses(listOf(ReflectionHelpers.callConstructor(LinkAddress::class.java,
            from(InetAddress::class.java, InetAddress.getByName(own)), from(Int::class.java, 32))))
        link.addRoute(ReflectionHelpers.callConstructor(RouteInfo::class.java, from(IpPrefix::class.java,
            ReflectionHelpers.callConstructor(IpPrefix::class.java,
                from(InetAddress::class.java, InetAddress.getByName(address)), from(Int::class.java, length.toInt())))))
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
        shadowOf(connectivity).setLinkProperties(connectivity.activeNetwork, link)
    }

    @Test
    fun onlyAVpnWithATailscaleAddressCounts() {
        network(NetworkCapabilities.TRANSPORT_WIFI, "192.168.1.7", "0.0.0.0/0")
        assertNull(access.current())
        // Mobile networks hand out the same range.
        network(NetworkCapabilities.TRANSPORT_CELLULAR, "100.70.1.2", "0.0.0.0/0")
        assertNull(access.current())
        network(NetworkCapabilities.TRANSPORT_VPN, "10.8.0.2", "0.0.0.0/0")
        assertNull(access.current())
        network(NetworkCapabilities.TRANSPORT_VPN, "100.70.1.2", "100.64.0.1/32")
        assertNotNull(access.current())
        assertTrue(access.current()!!.reaches("100.64.0.1"))
        assertFalse(access.current()!!.reaches("100.64.0.2"))
    }
}
