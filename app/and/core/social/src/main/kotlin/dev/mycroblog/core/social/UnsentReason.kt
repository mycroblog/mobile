package dev.mycroblog.core.social

import dev.mycroblog.core.model.PostFailure

/** Why a post of the queue was not sent. */
val PostFailure.message: Int
    get() = when (this) {
        PostFailure.EXPIRED -> R.string.unsent_expired
        PostFailure.SIGN_IN -> R.string.unsent_sign_in
        PostFailure.REJECTED -> R.string.unsent_rejected
        PostFailure.DRAFT -> R.string.unsent_draft
        PostFailure.MEDIA -> R.string.unsent_media
        PostFailure.CONFLICT -> R.string.unsent_conflict
        PostFailure.GONE -> R.string.unsent_gone
        PostFailure.SCHEDULE -> R.string.unsent_schedule
    }
