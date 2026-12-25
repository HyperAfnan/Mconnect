use std::collections::VecDeque;
use std::sync::{Mutex, MutexGuard};

/// All mutable buffer state, guarded by a single mutex so there is exactly one
/// lock order to reason about. The previous three-mutex layout allowed
/// `push()` (ready_chunks → is_prebuffering) to deadlock against `pop_frame()`
/// (is_prebuffering → ready_chunks) and wedge the whole WebSocket task.
struct Inner {
    byte_accumulator: Vec<u8>,
    ready_chunks: VecDeque<Vec<u8>>,
    is_prebuffering: bool,
}

/// A thread-safe adaptive jitter buffer designed for real-time 48kHz 16-bit mono PCM audio.
/// Decouples network packet arrival jitter from sound server playback clock.
pub struct JitterBuffer {
    chunk_size: usize,
    target_prebuffer_chunks: usize,
    max_chunks: usize,
    state: Mutex<Inner>,
}

impl JitterBuffer {
    /// Creates a new JitterBuffer.
    /// - `chunk_size`: number of bytes per frame (e.g. 1920 bytes for 20ms @ 48kHz mono s16le).
    /// - `target_prebuffer_chunks`: chunks to accumulate before starting playback (e.g. 3 = 60ms).
    /// - `max_chunks`: maximum chunks to hold before dropping oldest to bound latency (e.g. 8 = 160ms).
    pub fn new(chunk_size: usize, target_prebuffer_chunks: usize, max_chunks: usize) -> Self {
        assert!(chunk_size > 0, "jitter buffer chunk_size must be non-zero");
        Self {
            chunk_size,
            target_prebuffer_chunks,
            max_chunks,
            state: Mutex::new(Inner {
                byte_accumulator: Vec::with_capacity(chunk_size * 4),
                ready_chunks: VecDeque::with_capacity(max_chunks + 2),
                is_prebuffering: true,
            }),
        }
    }

    /// Recovers from poisoning so a single panic cannot turn every later audio
    /// call into another panic.
    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Pushes incoming network bytes into the buffer.
    /// Handles arbitrary byte lengths, slice reassembly, and frame boundary preservation.
    pub fn push(&self, data: &[u8]) {
        let mut inner = self.lock();
        inner.byte_accumulator.extend_from_slice(data);

        while inner.byte_accumulator.len() >= self.chunk_size {
            let chunk = inner
                .byte_accumulator
                .drain(..self.chunk_size)
                .collect::<Vec<u8>>();
            inner.ready_chunks.push_back(chunk);
        }

        // Drop oldest chunks if latency grows beyond max_chunks (e.g. after network pause burst)
        while inner.ready_chunks.len() > self.max_chunks {
            inner.ready_chunks.pop_front();
        }

        // Release pre-buffering gate once target cushion is reached
        if inner.ready_chunks.len() >= self.target_prebuffer_chunks {
            inner.is_prebuffering = false;
        }
    }

    /// Pops a 20ms audio frame for the audio server feeder.
    /// If the buffer is empty or pre-buffering, returns comfort silence (zeros)
    /// to prevent sound server underruns (xruns) and audible blast noise.
    pub fn pop_frame(&self) -> Vec<u8> {
        let mut inner = self.lock();
        if inner.is_prebuffering {
            return vec![0u8; self.chunk_size];
        }

        match inner.ready_chunks.pop_front() {
            Some(frame) => frame,
            None => {
                // Buffer starvation occurred: re-enter pre-buffering to rebuild
                // the jitter cushion and return comfort silence instead of
                // letting the pipe starve.
                inner.is_prebuffering = true;
                vec![0u8; self.chunk_size]
            }
        }
    }

    /// Resets the buffer to initial pre-buffering state and clears stored audio.
    /// Clears in place so allocation capacity survives mic stop/start cycles.
    pub fn reset(&self) {
        let mut inner = self.lock();
        inner.byte_accumulator.clear();
        inner.ready_chunks.clear();
        inner.is_prebuffering = true;
    }

    /// Returns current number of ready chunks waiting in the buffer.
    pub fn len(&self) -> usize {
        self.lock().ready_chunks.len()
    }

    #[allow(dead_code)]
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;
    use std::thread;
    use std::time::{Duration, Instant};

    #[test]
    fn test_jitter_buffer_prebuffering_and_silence() {
        let jb = JitterBuffer::new(10, 3, 5);
        // Initially in prebuffering: should return silence (zeros)
        let silence = jb.pop_frame();
        assert_eq!(silence, vec![0u8; 10]);

        // Push 2 chunks (less than target 3)
        jb.push(&[1u8; 20]);
        // Still prebuffering: should return silence
        let silence2 = jb.pop_frame();
        assert_eq!(silence2, vec![0u8; 10]);

        // Push 1 more chunk -> total 3 chunks reached!
        jb.push(&[2u8; 10]);
        // Now prebuffering unlocked: should pop ready frames
        let f1 = jb.pop_frame();
        assert_eq!(f1, vec![1u8; 10]);
        let f2 = jb.pop_frame();
        assert_eq!(f2, vec![1u8; 10]);
        let f3 = jb.pop_frame();
        assert_eq!(f3, vec![2u8; 10]);

        // Now empty: should gracefully return silence and re-enter pre-buffering
        let f_underrun = jb.pop_frame();
        assert_eq!(f_underrun, vec![0u8; 10]);
    }

    #[test]
    fn test_jitter_buffer_fragment_reassembly() {
        let jb = JitterBuffer::new(4, 2, 4);
        // Push odd fragmented slices: 3 bytes, then 5 bytes (total 8 bytes = 2 chunks)
        jb.push(&[1, 2, 3]);
        assert_eq!(jb.len(), 0);
        jb.push(&[4, 5, 6, 7, 8]);
        assert_eq!(jb.len(), 2);

        let f1 = jb.pop_frame();
        assert_eq!(f1, vec![1, 2, 3, 4]);
        let f2 = jb.pop_frame();
        assert_eq!(f2, vec![5, 6, 7, 8]);
    }

    #[test]
    fn test_jitter_buffer_latency_bounding() {
        let jb = JitterBuffer::new(4, 2, 3);
        // Push 5 chunks into a buffer with max capacity 3
        jb.push(&[1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5]);
        // Chunks 1 and 2 should have been dropped to keep latency bounded
        assert_eq!(jb.len(), 3);
        assert_eq!(jb.pop_frame(), vec![3, 3, 3, 3]);
        assert_eq!(jb.pop_frame(), vec![4, 4, 4, 4]);
        assert_eq!(jb.pop_frame(), vec![5, 5, 5, 5]);
    }

    #[test]
    fn test_reset_restores_initial_state() {
        let jb = JitterBuffer::new(4, 2, 4);
        jb.push(&[1, 2, 3, 4, 5, 6, 7, 8]);
        assert_eq!(jb.len(), 2);

        jb.reset();
        assert_eq!(jb.len(), 0);
        // Back to comfort silence, not queued audio.
        assert_eq!(jb.pop_frame(), vec![0u8; 4]);
    }

    #[test]
    #[should_panic(expected = "chunk_size must be non-zero")]
    fn test_zero_chunk_size_rejected() {
        let _ = JitterBuffer::new(0, 3, 8);
    }

    /// Regression guard for RST-01: the old three-mutex layout could deadlock
    /// producer against consumer. Any future reintroduction of nested locks
    /// should make this fail instead of hanging the suite.
    #[test]
    fn test_concurrent_push_pop_does_not_deadlock() {
        let jb = Arc::new(JitterBuffer::new(16, 2, 8));
        let producer_done = Arc::new(AtomicBool::new(false));
        let consumer_done = Arc::new(AtomicBool::new(false));

        let producer = {
            let jb = Arc::clone(&jb);
            let done = Arc::clone(&producer_done);
            thread::spawn(move || {
                for i in 0..200_000usize {
                    jb.push(&(i as u32).to_le_bytes());
                }
                done.store(true, Ordering::SeqCst);
            })
        };

        let consumer = {
            let jb = Arc::clone(&jb);
            let done = Arc::clone(&consumer_done);
            thread::spawn(move || {
                for _ in 0..400_000usize {
                    let _ = jb.pop_frame();
                }
                done.store(true, Ordering::SeqCst);
            })
        };

        let deadline = Instant::now() + Duration::from_secs(10);
        while !(producer_done.load(Ordering::SeqCst) && consumer_done.load(Ordering::SeqCst)) {
            assert!(Instant::now() < deadline, "jitter buffer deadlocked");
            thread::sleep(Duration::from_millis(5));
        }

        producer.join().unwrap();
        consumer.join().unwrap();
    }
}
