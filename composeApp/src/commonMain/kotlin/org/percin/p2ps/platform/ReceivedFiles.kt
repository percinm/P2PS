package org.percin.p2ps.platform

/**
 * Dosyayı "başka bilgisayardan geldi" diye işaretler; Windows böyle bir programı açmadan önce uyarır (SmartScreen).
 * Yalnızca Windows'ta iş yapar. Disk biçimi desteklemiyorsa sessizce geçer.
 */
expect fun markAsReceived(path: String)
