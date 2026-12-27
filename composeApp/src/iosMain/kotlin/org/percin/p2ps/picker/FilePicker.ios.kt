package org.percin.p2ps.picker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject

/**
 * iOS dosya seçici (UIDocumentPickerViewController).
 * `asCopy = true` olduğundan dosya uygulamanın geçici klasörüne kopyalanır; böylece
 * güvenlik kapsamlı URL yönetimi gerekmeden normal bir yol üzerinden okunabilir.
 *
 * NOT: Bu dosya macOS/Xcode olmadan derlenemediği için yazılırken derlenmedi.
 */
private class FilePicker(private val onFilesPicked: (List<PickedFile>) -> Unit) {

    // Delegate'in UIKit tarafından zayıf tutulması nedeniyle güçlü referans burada saklanır.
    private var delegate: PickerDelegate? = null

    fun launch() {
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf(UTTypeItem),
            asCopy = true
        )
        picker.allowsMultipleSelection = true
        val d = PickerDelegate(onFilesPicked)
        delegate = d
        picker.delegate = d
        topViewController()?.presentViewController(picker, animated = true, completion = null)
    }
}

@Composable
actual fun rememberFilePicker(onPicked: (List<PickedFile>) -> Unit): () -> Unit = remember { FilePicker(onPicked) }::launch

private class PickerDelegate(
    private val onPicked: (List<PickedFile>) -> Unit
) : NSObject(), UIDocumentPickerDelegateProtocol {

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        onPicked(didPickDocumentsAtURLs.mapNotNull { (it as? NSURL)?.let(::pickedFile) })
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        onPicked(emptyList())
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun pickedFile(url: NSURL): PickedFile? {
    val path = url.path ?: return null
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    return PickedFile(
        name = url.lastPathComponent ?: "dosya",
        size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L,
        mimeType = "application/octet-stream",
        absolutePath = path
    )
}

private fun topViewController(): UIViewController? {
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (top?.presentedViewController != null) top = top.presentedViewController
    return top
}
