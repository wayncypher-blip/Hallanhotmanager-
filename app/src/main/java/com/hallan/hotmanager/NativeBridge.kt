package com.hallan.hotmanager

interface Cb { fun onBytes(n: Long): Boolean }   // return false to cancel

object NativeBridge {
    init { System.loadLibrary("hallan") }
    @JvmStatic external fun listDir(path: String): Array<String>
    @JvmStatic external fun scanCategory(root: String, cat: Int, limit: Int): Array<String>
    @JvmStatic external fun categoryOf(name: String): Int
    @JvmStatic external fun readBytes(path: String, maxBytes: Int): ByteArray?
    @JvmStatic external fun writeBytes(path: String, data: ByteArray): Boolean
    @JvmStatic external fun scanStats(root: String): Array<String>
    @JvmStatic external fun searchFiles(root: String, query: String, limit: Int): Array<String>
    @JvmStatic external fun copyFile(src: String, dst: String, cb: Cb): Boolean
}
