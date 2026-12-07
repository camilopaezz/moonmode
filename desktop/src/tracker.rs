//! Which mode reports to trust after a SET. Port of the settle rules in
//! `ModePoll` (`ble/St2GattClient.kt`).
//!
//! The earbuds send nothing for a SET, and GET keeps reporting the previous
//! mode for more than 1.5 s while the transition plays. So after a SET the
//! daemon shows the requested mode, waits 2 s before polling, and ignores
//! reports of other modes until two consecutive polls agree with the request,
//! or 10 s pass, so a failed SET cannot hide the real mode for long.
//!
//! The daemon sends one request at a time, so `ModePoll`'s generation
//! counting (for reads racing a SET over BLE) is not needed here.

use crate::protocol::Mode;

const SETTLE_MS: u64 = 2_000;
const CONFIRM_MS: u64 = 10_000;

#[derive(Default)]
pub struct ModeTracker {
    expected: Option<Mode>,
    poll_after: u64,
    confirm_by: u64,
    matching: u8,
}

impl ModeTracker {
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    /// A SET was written at `now`.
    pub fn on_set(&mut self, mode: Mode, now: u64) {
        self.expected = Some(mode);
        self.matching = 0;
        self.poll_after = now + SETTLE_MS;
        self.confirm_by = now + CONFIRM_MS;
    }

    pub fn may_poll(&self, now: u64) -> bool {
        now >= self.poll_after
    }

    /// The earliest time a poll may be sent.
    pub fn poll_after(&self) -> u64 {
        self.poll_after
    }

    /// Whether a GET report should replace the shown mode.
    pub fn accept(&mut self, mode: Mode, now: u64) -> bool {
        let Some(expected) = self.expected else {
            return true;
        };
        if now >= self.confirm_by {
            self.expected = None;
            return true;
        }
        if mode != expected {
            self.matching = 0;
            return false;
        }
        // A rapid A -> B -> A can produce an early report of the first A, so
        // two consecutive matches are needed before other modes count again.
        self.matching += 1;
        if self.matching >= 2 {
            self.expected = None;
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trusts_reports_without_a_pending_set() {
        let mut t = ModeTracker::default();
        assert!(t.may_poll(0));
        assert!(t.accept(Mode::Anc, 0));
        assert!(t.accept(Mode::Off, 10));
    }

    #[test]
    fn waits_two_seconds_after_a_set() {
        let mut t = ModeTracker::default();
        t.on_set(Mode::Anc, 1_000);
        assert!(!t.may_poll(2_999));
        assert!(t.may_poll(3_000));
    }

    #[test]
    fn ignores_stale_reports_until_two_matches() {
        let mut t = ModeTracker::default();
        t.on_set(Mode::Anc, 0);
        assert!(!t.accept(Mode::Off, 2_000), "transition still playing");
        assert!(t.accept(Mode::Anc, 4_000));
        assert!(!t.accept(Mode::Off, 6_000), "one match is not enough");
        assert!(t.accept(Mode::Anc, 8_000));
        assert!(t.accept(Mode::Anc, 8_500));
        assert!(
            t.accept(Mode::Off, 9_000),
            "changed on the earbuds after confirmation"
        );
    }

    #[test]
    fn gives_up_on_a_set_that_never_applies() {
        let mut t = ModeTracker::default();
        t.on_set(Mode::Transparency, 0);
        assert!(!t.accept(Mode::Off, 9_999));
        assert!(t.accept(Mode::Off, 10_000));
        assert!(t.accept(Mode::Anc, 10_001));
    }
}
