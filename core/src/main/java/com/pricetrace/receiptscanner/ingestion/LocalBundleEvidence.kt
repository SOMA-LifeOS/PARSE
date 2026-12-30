package com.pricetrace.receiptscanner.ingestion

import com.pricetrace.receiptscanner.domain.StableIds
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest

/** Check the unchanged local import before confirming edits. Each platform confines paths to its session directory. */
fun verifyLocalBundleEvidence(
    rawJson: String,
    canonicalSha256: String,
    manifestJson: String,
    resolve: (YeonsikBundleEvidence) -> File,
) {
    val manifest = YeonsikBundleManifestCodec.decode(manifestJson)
    require(StableIds.sha256(rawJson) == manifest.canonicalSha256 && manifest.canonicalSha256 == canonicalSha256) {
        "원본 내용이 달라졌습니다. 처음 가져온 자료를 다시 확인하세요."
    }
    for (source in manifest.evidence) {
        val file = resolve(source)
        require(file.isFile && file.canRead() && file.length() == source.byteSize) {
            "원본 파일을 읽을 수 없습니다. 처음 가져온 자료를 다시 확인하세요."
        }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { stream ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (stream.read(buffer) >= 0) { /* Feed all bytes to the digest. */ }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == source.sha256) {
            "원본 파일이 달라졌습니다. 처음 가져온 자료를 다시 확인하세요."
        }
    }
}
