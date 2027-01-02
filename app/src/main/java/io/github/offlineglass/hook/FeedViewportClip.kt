package io.github.offlineglass.hook

import android.view.ViewGroup

/**
 * Only the verified parents of a full-bleed feed may allow child overflow.
 * ViewGroup.dispatchDraw applies its padding clip independently of clipChildren.
 * Keep inset padding for measurement, touch targets and first/last scroll anchors.
 */
internal class FeedViewportClip(private val feed: ViewGroup, vararg parents: ViewGroup) {
    private class Parent(val view: ViewGroup) {
        val children = view.clipChildren
        val padding = view.clipToPadding
    }
    private val owners = parents.map { Parent(it) }.toTypedArray()
    private val feedPadding = feed.clipToPadding

    fun extend() {
        for (owner in owners) {
            val view = owner.view
            if (view.clipChildren) view.clipChildren = false
            if (view.clipToPadding) view.clipToPadding = false
        }
        if (feed.clipToPadding) feed.clipToPadding = false
    }

    fun restore() {
        for (owner in owners) {
            if (!owner.view.clipChildren) owner.view.clipChildren = owner.children
            if (!owner.view.clipToPadding) owner.view.clipToPadding = owner.padding
        }
        if (!feed.clipToPadding) feed.clipToPadding = feedPadding
    }
}
