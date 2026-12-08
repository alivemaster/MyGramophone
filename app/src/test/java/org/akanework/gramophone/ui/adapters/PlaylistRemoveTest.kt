/*
 *     Copyright (C) 2026 alivemaster
 *
 *     MyGramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     MyGramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.ui.adapters

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistRemoveTest {
    @Test
    fun keepsFileOrderOfTheSameSong() {
        val source = listOf("a", "b", "a")
        val shown = listOf("a", "a", "b")
        assertEquals(0, playlistFileOccurrence(source, shown, 0, false))
        assertEquals(1, playlistFileOccurrence(source, shown, 1, false))
        assertEquals(0, playlistFileOccurrence(source, listOf("b", "a", "a"), 1, false))
        assertEquals(1, playlistFileOccurrence(source, listOf("b", "a", "a"), 2, false))
    }

    @Test
    fun naturalOrderDescendingReversesCopies() {
        val source = listOf("a", "b", "a")
        val shown = listOf("a", "b", "a")
        assertEquals(1, playlistFileOccurrence(source, shown, 0, true))
        assertEquals(0, playlistFileOccurrence(source, shown, 2, true))
    }

    @Test
    fun rejectsARowThatIsNotInTheFile() {
        assertNull(playlistFileOccurrence(listOf("a"), listOf("a"), 1, false))
        assertNull(playlistFileOccurrence(emptyList(), listOf("a"), 0, false))
    }
}
