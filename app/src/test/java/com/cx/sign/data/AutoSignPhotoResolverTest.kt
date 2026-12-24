package com.cx.sign.data

import com.cx.sign.network.SignResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSignPhotoResolverTest {

    private fun config(): AutoSignConfig = AutoSignConfig(
        defaultCourse = CourseSignSettings(
            photoObjectId = "default-course",
            photoLocalPath = "/gallery/default_course.jpg",
            signOutPolicy = SignOutPolicy(
                photoObjectId = "default-signout",
                photoLocalPath = "/gallery/default_signout.jpg"
            )
        ),
        defaultGroup = GroupSignSettings(
            photoObjectId = "default-group",
            photoLocalPath = "/gallery/default_group.jpg"
        ),
        slots = listOf(
            AutoSignSlot(
                id = "slot-independent",
                day = 1,
                startMinute = 480,
                endMinute = 600,
                courseSettings = CourseSignSettings(
                    photoObjectId = "slot-course",
                    photoLocalPath = "/gallery/slot_course.jpg",
                    signOutPolicy = SignOutPolicy(
                        photoObjectId = "slot-signout",
                        photoLocalPath = "/gallery/slot_signout.jpg"
                    )
                ),
                groupSettings = GroupSignSettings(
                    photoObjectId = "slot-group",
                    photoLocalPath = "/gallery/slot_group.jpg"
                )
            ),
            AutoSignSlot(
                id = "slot-inherit",
                day = 2,
                startMinute = 480,
                endMinute = 600,
                courseSettings = CourseSignSettings(
                    photoObjectId = "",
                    photoLocalPath = "",
                    signOutPolicy = SignOutPolicy(photoObjectId = "")
                ),
                groupSettings = GroupSignSettings(photoObjectId = "")
            )
        )
    )

    @Test
    fun coursePhotoUpdatesCorrectFieldFollowingInheritance() {
        val slot = config().slots.first { it.id == "slot-independent" }
        val updatedIndependent = config().withPhotoObjectId(
            AutoSignPhotoKind.COURSE, slot.id, "new-oid", "/gallery/new.jpg"
        )
        assertEquals("new-oid", updatedIndependent.coursePhotoFor(updatedIndependent.slots.first { it.id == slot.id }))
        assertEquals("default-course", updatedIndependent.defaultCourse.photoObjectId)

        val inheritSlot = config().slots.first { it.id == "slot-inherit" }
        val updatedDefault = config().withPhotoObjectId(
            AutoSignPhotoKind.COURSE, inheritSlot.id, "new-oid", "/gallery/new.jpg"
        )
        assertEquals("new-oid", updatedDefault.coursePhotoFor(inheritSlot))
        assertEquals("new-oid", updatedDefault.defaultCourse.photoObjectId)
        assertEquals("", updatedDefault.slots.first { it.id == "slot-inherit" }.courseSettings?.photoObjectId)
    }

    @Test
    fun signOutPhotoUpdatesCorrectFieldFollowingInheritance() {
        val slot = config().slots.first { it.id == "slot-independent" }
        val updatedIndependent = config().withPhotoObjectId(
            AutoSignPhotoKind.SIGN_OUT, slot.id, "new-signout", "/gallery/new.jpg"
        )
        val updatedSlot = updatedIndependent.slots.first { it.id == slot.id }
        assertEquals("new-signout", updatedIndependent.signOutPhotoFor(updatedSlot))
        assertEquals("slot-course", updatedIndependent.coursePhotoFor(updatedSlot))

        val updatedDefaultSignOut = config().withPhotoObjectId(
            AutoSignPhotoKind.SIGN_OUT, null, "new-default-signout", "/gallery/new.jpg"
        )
        assertEquals("new-default-signout", updatedDefaultSignOut.defaultCourse.signOutPolicy.photoObjectId)
        assertEquals("default-course", updatedDefaultSignOut.defaultCourse.photoObjectId)

        // 签退独立照片为空且课程独立照片为空时，应回退并更新默认课程照片（与 signOutPhotoFor 一致）
        val inheritSlot = config().slots.first { it.id == "slot-inherit" }
        val updatedInherited = config().withPhotoObjectId(
            AutoSignPhotoKind.SIGN_OUT, inheritSlot.id, "new-course-fallback", "/gallery/new.jpg"
        )
        assertEquals("new-course-fallback", updatedInherited.signOutPhotoFor(inheritSlot))
        assertEquals("new-course-fallback", updatedInherited.defaultCourse.photoObjectId)
        assertEquals("default-signout", updatedInherited.defaultCourse.signOutPolicy.photoObjectId)
    }

    @Test
    fun groupPhotoUpdatesCorrectFieldFollowingInheritance() {
        val slot = config().slots.first { it.id == "slot-independent" }
        val updatedIndependent = config().withPhotoObjectId(
            AutoSignPhotoKind.GROUP, slot.id, "new-group", "/gallery/new.jpg"
        )
        assertEquals("new-group", updatedIndependent.groupPhotoFor(updatedIndependent.slots.first { it.id == slot.id }))
        assertEquals("default-group", updatedIndependent.defaultGroup.photoObjectId)

        val inheritSlot = config().slots.first { it.id == "slot-inherit" }
        val updatedDefault = config().withPhotoObjectId(
            AutoSignPhotoKind.GROUP, inheritSlot.id, "new-group-default", "/gallery/new.jpg"
        )
        assertEquals("new-group-default", updatedDefault.groupPhotoFor(inheritSlot))
        assertEquals("new-group-default", updatedDefault.defaultGroup.photoObjectId)
    }

    private fun upload(
        imageId: String,
        objectId: String,
        hash: String,
        status: String = GalleryCloudUpload.STATUS_OK
    ): GalleryCloudUpload = GalleryCloudUpload(
        accountKey = "test-account",
        imageId = imageId,
        sourceHash = hash,
        objectId = objectId,
        status = status
    )

    @Test
    fun reusesLatestPreuploadedObjectIdWhenAutoConfigSnapshotIsStale() {
        val uploads = mapOf(
            "test-account|img_new" to upload("img_new", "oid_new", "hash_new")
        )
        // 自动配置仍是旧 objectId，但同一张图库图片的预上传映射已刷新为新 objectId
        val hit = AutoSignPhotoResolver.selectUsableUpload(
            configuredObjectId = "oid_old",
            galleryImageId = "img_new",
            galleryHash = "hash_new",
            fileHash = "hash_new",
            uploads = uploads
        )
        assertEquals("oid_new", hit?.objectId)
    }

    @Test
    fun oldSignPhotoCopyMatchesPreuploadMappingByHashEvenWithoutGalleryPath() {
        val uploads = mapOf(
            "test-account|img_new" to upload("img_new", "oid_new", "hash_new")
        )
        val hit = AutoSignPhotoResolver.selectUsableUpload(
            configuredObjectId = "oid_old",
            galleryImageId = null,
            galleryHash = "",
            fileHash = "hash_new",
            uploads = uploads
        )
        assertEquals("oid_new", hit?.objectId)
    }

    @Test
    fun configuredObjectIdMappingTakesPriorityOverUnrelatedPreviewPath() {
        val uploads = mapOf(
            "test-account|img_a" to upload("img_a", "oid_a", "hash_a"),
            "test-account|img_b" to upload("img_b", "oid_b", "hash_b")
        )
        val hit = AutoSignPhotoResolver.selectUsableUpload(
            configuredObjectId = "oid_a",
            galleryImageId = "img_b",
            galleryHash = "hash_b",
            fileHash = "hash_b",
            uploads = uploads
        )
        assertEquals("oid_a", hit?.objectId)
    }

    @Test
    fun blockedInvalidOrHashMismatchedMappingsAreNotReused() {
        val blocked = mapOf(
            "test-account|img_blocked" to upload("img_blocked", "", "hash_blocked", GalleryCloudUpload.STATUS_BLOCKED)
        )
        assertTrue(
            AutoSignPhotoResolver.selectUsableUpload(
                "oid_old", "img_blocked", "hash_blocked", "", blocked
            ) == null
        )
        val invalid = mapOf(
            "test-account|img_invalid" to upload("img_invalid", "oid_invalid", "hash_invalid", GalleryCloudUpload.STATUS_INVALID)
        )
        assertTrue(
            AutoSignPhotoResolver.selectUsableUpload(
                "oid_old", "img_invalid", "hash_invalid", "", invalid
            ) == null
        )
        val okButDifferentContent = mapOf(
            "test-account|img_changed" to upload("img_changed", "oid_changed", "hash_old")
        )
        assertTrue(
            AutoSignPhotoResolver.selectUsableUpload(
                "oid_old", "img_changed", "hash_new", "hash_new", okButDifferentContent
            ) == null
        )
    }

    @Test
    fun importedPhotosWithOnlyLocalPathKeepTheirOwnScopeAndCanBeBackfilled() {
        val cfg = AutoSignConfig(
            defaultCourse = CourseSignSettings(
                photoObjectId = "",
                photoLocalPath = "/import/default_course.jpg",
                signOutPolicy = SignOutPolicy(
                    photoObjectId = "",
                    photoLocalPath = "/import/default_signout.jpg"
                )
            ),
            defaultGroup = GroupSignSettings(
                photoObjectId = "",
                photoLocalPath = "/import/default_group.jpg"
            ),
            slots = listOf(
                AutoSignSlot(
                    id = "slot-imported",
                    day = 1,
                    startMinute = 480,
                    endMinute = 600,
                    courseSettings = CourseSignSettings(
                        photoObjectId = "",
                        photoLocalPath = "/import/slot_course.jpg",
                        signOutPolicy = SignOutPolicy(
                            photoObjectId = "",
                            photoLocalPath = "/import/slot_signout.jpg"
                        )
                    ),
                    groupSettings = GroupSignSettings(
                        photoObjectId = "",
                        photoLocalPath = "/import/slot_group.jpg"
                    )
                )
            )
        )
        val slot = cfg.slots.first()
        // 导入后仅剩本地路径：三类照片都必须保留各自作用域，不能因为 objectId 为空而错误回退到默认/其他照片。
        assertEquals("/import/slot_course.jpg", cfg.photoRefFor(AutoSignPhotoKind.COURSE, slot).localPath)
        assertEquals("/import/slot_signout.jpg", cfg.photoRefFor(AutoSignPhotoKind.SIGN_OUT, slot).localPath)
        assertEquals("/import/slot_group.jpg", cfg.photoRefFor(AutoSignPhotoKind.GROUP, slot).localPath)

        val updated = cfg
            .withPhotoObjectId(AutoSignPhotoKind.COURSE, slot.id, "new-slot-course")
            .withPhotoObjectId(AutoSignPhotoKind.SIGN_OUT, slot.id, "new-slot-signout")
            .withPhotoObjectId(AutoSignPhotoKind.GROUP, slot.id, "new-slot-group")
        val updatedSlot = updated.slots.first()
        assertEquals("new-slot-course", updatedSlot.courseSettings?.photoObjectId)
        assertEquals("new-slot-signout", updatedSlot.courseSettings?.signOutPolicy?.photoObjectId)
        assertEquals("new-slot-group", updatedSlot.groupSettings?.photoObjectId)
        assertEquals("", updated.defaultCourse.photoObjectId)
        assertEquals("", updated.defaultCourse.signOutPolicy.photoObjectId)
        assertEquals("", updated.defaultGroup.photoObjectId)

        val defaultsOnly = cfg.copy(slots = emptyList())
        assertEquals("/import/default_course.jpg", defaultsOnly.photoRefFor(AutoSignPhotoKind.COURSE, null).localPath)
        assertEquals("/import/default_signout.jpg", defaultsOnly.photoRefFor(AutoSignPhotoKind.SIGN_OUT, null).localPath)
        assertEquals("/import/default_group.jpg", defaultsOnly.photoRefFor(AutoSignPhotoKind.GROUP, null).localPath)
    }

    @Test
    fun photoCredentialFailureDetectionIsScopedToPhotoErrors() {
        assertTrue(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.NEED_PHOTO, null))
        assertTrue(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.UNKNOWN, "照片凭证已失效"))
        assertTrue(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.UNKNOWN, "objectId invalid"))
        assertFalse(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.UNKNOWN, "签到活动已结束"))
        assertFalse(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.UNKNOWN, null))
        assertFalse(AutoSignPhotoResolver.isPhotoCredentialFailure(SignResult.SUCCESS, "照片"))
    }
}