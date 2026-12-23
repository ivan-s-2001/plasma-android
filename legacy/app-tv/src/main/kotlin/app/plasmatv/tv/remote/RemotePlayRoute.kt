package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import app.plasmatv.tv.ui.navigation.*

internal fun remotePlayRoute(command: Command, operation: String, releaseHash: (String, String) -> String?): Sources =
    when (val args = command.args) {
        is PlayAutoArgs -> {
            val id = mediaId(args.mediaKey)
            Sources.watch(Details(id), args.episode?.core(id)).copy(remoteOperationId = operation)
        }
        is PlayReleaseArgs -> {
            val id = mediaId(args.mediaKey)
            args.episode?.core(id) // Validate episode identity before the TV changes navigation.
            val hash = releaseHash(args.releaseId, args.sourceId)
            require(args.infoHash == null || args.infoHash == hash)
            require(args.fileId.toInt() >= 0)
            Sources(args.mediaKey, season = args.episode?.season ?: -1, episode = args.episode?.episode ?: -1,
                releaseId = args.releaseId, sourceId = args.sourceId, infoHash = hash,
                fileId = args.fileId, remoteOperationId = operation)
        }
        else -> fail(ErrorCode.BAD_REQUEST)
    }
