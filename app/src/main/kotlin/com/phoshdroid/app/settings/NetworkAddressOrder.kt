package com.phoshdroid.app.settings

import java.net.InetAddress

/** Display order: IPv4 before IPv6, then the full unsigned numeric address within each family. */
object NetworkAddressOrder : Comparator<InetAddress> {
    override fun compare(left: InetAddress, right: InetAddress): Int {
        val a = left.address
        val b = right.address
        if (a.size != b.size) return a.size.compareTo(b.size)
        for (i in a.indices) {
            val difference = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return 0
    }
}
