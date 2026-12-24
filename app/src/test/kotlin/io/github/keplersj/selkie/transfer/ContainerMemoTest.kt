package io.github.keplersj.selkie.transfer

import io.github.keplersj.selkie.transfer.ContainerMemo.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerMemoTest {
    private val default = Entry("default", "ghcr.io/projectbluefin/bluefin-lts:stable")
    private val work = Entry("work", "quay.io/centos-bootc/centos-bootc:stream10")

    @Test fun round_trips() {
        assertEquals(listOf(default, work), ContainerMemo.decode(ContainerMemo.encode(listOf(default, work))))
        assertEquals(emptyList<Entry>(), ContainerMemo.decode(null))
        assertEquals(emptyList<Entry>(), ContainerMemo.decode(""))
    }

    @Test fun a_restored_file_is_not_trusted() {
        val bad = listOf("../etc\tghcr.io/a/b:c", "ok\tghcr.io/a/b:c; rm -rf", "ok2\t", "three\tfields\there", "noimage",
            "dup\tghcr.io/a/b:1", "dup\tghcr.io/a/b:2").joinToString("\n")
        assertEquals(listOf(Entry("dup", "ghcr.io/a/b:1")), ContainerMemo.decode(bad))
        assertTrue(ContainerMemo.isImageRef("ghcr.io/pinniped-os/droidc/harbor@sha256:0123abcd"))
        assertFalse(ContainerMemo.isImageRef("ghcr.io/a b"))
        assertFalse(ContainerMemo.isImageRef(""))
        assertFalse(ContainerMemo.isImageRef("x".repeat(513)))
    }

    @Test fun installed_containers_are_remembered_and_the_backups_stay() {
        // On the new phone nothing is installed yet: the first look must not empty the list.
        assertEquals(listOf(default, work), ContainerMemo.remember(listOf(default, work), emptyList()))
        // Once default is created again, with another image, that is what is remembered.
        val changed = Entry("default", "ghcr.io/pinniped-os/droidc/harbor:latest")
        assertEquals(listOf(changed, work), ContainerMemo.remember(listOf(default, work), listOf(changed)))
        assertEquals(listOf(default), ContainerMemo.remember(emptyList(), listOf(default)))
    }

    @Test fun missing_is_what_the_backup_brought_and_this_phone_lacks() {
        assertEquals(listOf(work), ContainerMemo.missing(listOf(default, work), listOf("default")))
        assertEquals(emptyList<Entry>(), ContainerMemo.missing(listOf(default), listOf("default", "other")))
        assertEquals(listOf(default), ContainerMemo.forget(listOf(default, work), "work"))
    }
}
