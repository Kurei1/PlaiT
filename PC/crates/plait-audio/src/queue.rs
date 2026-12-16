//! Queue navigation supporting linear, shuffle, and repeat modes.

use plait_core::model::Track;
use plait_core::settings::RepeatMode;
use rand::seq::SliceRandom;

/// Stateful playback queue with shuffle order and repeat semantics.
#[derive(Debug, Default, Clone)]
pub struct PlaybackQueue {
    tracks: Vec<Track>,
    order: Vec<usize>,
    order_pos: Option<usize>,
    shuffle: bool,
    repeat_mode: RepeatMode,
}

impl PlaybackQueue {
    /// Replaces the queue with `tracks`, starting at `start_index`.
    pub fn set_tracks(&mut self, tracks: Vec<Track>, start_index: usize) {
        self.tracks = tracks;
        self.rebuild_order(Some(start_index));
    }

    /// Selects a specific track index in `tracks`.
    pub fn select(&mut self, index: usize) -> Option<&Track> {
        if index >= self.tracks.len() {
            return None;
        }
        if let Some(pos) = self.order.iter().position(|&i| i == index) {
            self.order_pos = Some(pos);
        } else {
            self.rebuild_order(Some(index));
        }
        self.current()
    }

    /// Returns the currently active track.
    pub fn current(&self) -> Option<&Track> {
        let pos = self.order_pos?;
        let idx = *self.order.get(pos)?;
        self.tracks.get(idx)
    }

    /// Returns the current track index inside `tracks`.
    pub fn current_index(&self) -> Option<usize> {
        let pos = self.order_pos?;
        self.order.get(pos).copied()
    }

    /// Updates the `local_uri` for a queued track after on-demand cloud buffering.
    pub fn set_track_local_uri(&mut self, track_id: i64, local_uri: String) {
        for t in &mut self.tracks {
            if t.id == track_id {
                t.local_uri = Some(local_uri.clone());
            }
        }
    }

    /// Clears any cached HTTP/HTTPS stream URL for `track_id` so it can be re-resolved on demand.
    /// Local filesystem paths are preserved untouched.
    pub fn clear_remote_uri(&mut self, track_id: i64) {
        for t in &mut self.tracks {
            if t.id == track_id {
                let is_remote = t
                    .local_uri
                    .as_deref()
                    .is_some_and(|u| u.starts_with("http://") || u.starts_with("https://"));
                if is_remote {
                    t.local_uri = None;
                }
            }
        }
    }

    /// Returns the number of tracks in the queue.
    pub fn len(&self) -> usize {
        self.tracks.len()
    }

    /// Returns true if the queue has no tracks.
    pub fn is_empty(&self) -> bool {
        self.tracks.is_empty()
    }

    /// Removes the track at `index` in `tracks`, keeping `order` and `order_pos` consistent.
    pub fn remove_at(&mut self, index: usize) -> Option<Track> {
        if index >= self.tracks.len() {
            return None;
        }
        let cur_pos = self.order_pos;
        let removed = self.tracks.remove(index);
        if self.tracks.is_empty() {
            self.order.clear();
            self.order_pos = None;
            return Some(removed);
        }

        if let Some(removed_pos) = self.order.iter().position(|&i| i == index) {
            self.order.remove(removed_pos);
            for i in &mut self.order {
                if *i > index {
                    *i -= 1;
                }
            }
            self.order_pos = match cur_pos {
                Some(cp) if cp < removed_pos => Some(cp),
                Some(cp) if cp > removed_pos => Some(cp - 1),
                Some(cp) => Some(cp.min(self.order.len() - 1)),
                None => Some(0),
            };
        } else {
            self.rebuild_order(None);
        }

        Some(removed)
    }

    /// Clears all tracks and resets playback position.
    pub fn clear(&mut self) {
        self.tracks.clear();
        self.order.clear();
        self.order_pos = None;
    }

    /// Updates shuffle mode, keeping the currently playing track active.
    pub fn set_shuffle(&mut self, shuffle: bool) {
        if self.shuffle == shuffle {
            return;
        }
        let cur = self.current_index();
        self.shuffle = shuffle;
        self.rebuild_order(cur);
    }

    /// Updates repeat mode.
    pub fn set_repeat(&mut self, repeat_mode: RepeatMode) {
        self.repeat_mode = repeat_mode;
    }

    pub fn shuffle(&self) -> bool {
        self.shuffle
    }

    pub fn repeat_mode(&self) -> RepeatMode {
        self.repeat_mode
    }

    /// Advances to the next track according to repeat & shuffle state.
    pub fn next(&mut self, auto_advance: bool) -> Option<&Track> {
        if self.tracks.is_empty() || self.order.is_empty() {
            return None;
        }
        let Some(cur) = self.order_pos else {
            self.order_pos = Some(0);
            return self.current();
        };
        if auto_advance && self.repeat_mode == RepeatMode::One {
            return self.current();
        }
        if cur + 1 < self.order.len() {
            self.order_pos = Some(cur + 1);
            self.current()
        } else if self.repeat_mode == RepeatMode::All || (!auto_advance && self.order.len() == 1) {
            self.order_pos = Some(0);
            self.current()
        } else if !auto_advance && self.repeat_mode == RepeatMode::One {
            self.current()
        } else {
            None
        }
    }

    /// Moves to the previous track.
    pub fn previous(&mut self) -> Option<&Track> {
        if self.tracks.is_empty() || self.order.is_empty() {
            return None;
        }
        let cur = self
            .order_pos
            .unwrap_or(0)
            .min(self.order.len().saturating_sub(1));
        if cur > 0 {
            self.order_pos = Some(cur - 1);
        } else if self.repeat_mode == RepeatMode::All {
            self.order_pos = Some(self.order.len() - 1);
        } else {
            self.order_pos = Some(0);
        }
        self.current()
    }

    fn rebuild_order(&mut self, anchor_track_idx: Option<usize>) {
        if self.tracks.is_empty() {
            self.order.clear();
            self.order_pos = None;
            return;
        }
        let anchor = anchor_track_idx.filter(|&i| i < self.tracks.len());
        let mut indices: Vec<usize> = (0..self.tracks.len()).collect();
        if self.shuffle {
            let mut rng = rand::thread_rng();
            indices.shuffle(&mut rng);
            if let Some(a) = anchor {
                if let Some(pos) = indices.iter().position(|&i| i == a) {
                    indices.swap(0, pos);
                }
            }
            self.order = indices;
            self.order_pos = Some(0);
        } else {
            self.order = indices;
            self.order_pos = anchor.or(Some(0));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str) -> Track {
        Track {
            id: 0,
            playlist_id: "pl".into(),
            video_id: id.into(),
            title: id.into(),
            channel: "ch".into(),
            duration_seconds: 60,
            thumbnail_url: None,
            blur_thumb: false,
            local_uri: None,
            size_bytes: 0,
        }
    }

    #[test]
    fn queue_linear_and_repeat_modes() {
        let mut q = PlaybackQueue::default();
        q.set_tracks(vec![track("a"), track("b"), track("c")], 0);
        assert_eq!(q.current().unwrap().video_id, "a");
        assert_eq!(q.next(true).unwrap().video_id, "b");
        assert_eq!(q.next(true).unwrap().video_id, "c");
        assert!(q.next(true).is_none());

        q.set_repeat(RepeatMode::All);
        assert_eq!(q.next(true).unwrap().video_id, "a");
        assert_eq!(q.previous().unwrap().video_id, "c");

        q.set_repeat(RepeatMode::One);
        assert_eq!(q.next(true).unwrap().video_id, "c");
    }

    #[test]
    fn queue_shuffle_keeps_anchor_first() {
        let mut q = PlaybackQueue::default();
        let list: Vec<Track> = (0..10).map(|i| track(&format!("t{i}"))).collect();
        q.set_shuffle(true);
        q.set_tracks(list, 4);
        assert_eq!(q.current().unwrap().video_id, "t4");
    }

    #[test]
    fn queue_clear_remote_uri_only_clears_http_urls() {
        let mut q = PlaybackQueue::default();
        let mut remote = track("r1");
        remote.id = 10;
        remote.local_uri = Some("https://cdn.example.com/audio.m4a".into());
        let mut local = track("l1");
        local.id = 20;
        local.local_uri = Some("/music/song.mp3".into());
        q.set_tracks(vec![remote, local], 0);

        q.clear_remote_uri(10);
        q.clear_remote_uri(20);

        assert_eq!(q.current().unwrap().local_uri, None);
        assert_eq!(
            q.next(false).unwrap().local_uri.as_deref(),
            Some("/music/song.mp3")
        );
    }

    #[test]
    fn queue_empty_out_of_bounds_and_remove_edge_cases() {
        let mut q = PlaybackQueue::default();
        assert!(q.is_empty());
        assert!(q.current().is_none());
        assert!(q.current_index().is_none());
        assert!(q.next(true).is_none());
        assert!(q.next(false).is_none());
        assert!(q.previous().is_none());
        assert!(q.select(0).is_none());
        assert!(q.remove_at(0).is_none());

        q.set_tracks(vec![track("a"), track("b"), track("c")], 99);
        assert_eq!(q.len(), 3);
        assert_eq!(q.current().unwrap().video_id, "a");
        assert_eq!(q.previous().unwrap().video_id, "a");

        // Removing the active track advances safely without out-of-bounds.
        let removed = q.remove_at(0).unwrap();
        assert_eq!(removed.video_id, "a");
        assert_eq!(q.current().unwrap().video_id, "b");
        assert_eq!(q.current_index(), Some(0));

        // Removing the last track keeps position clamped.
        assert_eq!(q.next(false).unwrap().video_id, "c");
        q.remove_at(1);
        assert_eq!(q.current().unwrap().video_id, "b");

        q.clear();
        assert!(q.is_empty());
        assert!(q.current().is_none());
    }
}
