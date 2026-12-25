use postbox_core::archive::ArchiveTable;
use postbox_core::hibernate::{HibernateRule, HibernateTarget};
use postbox_core::{ChatKey, Provider};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Hibernation {
    pub wake_at_unix: i64,
    pub workspace: bool,
}

pub struct LocalFlags {
    pub archive: ArchiveTable,
    pub hibernations: Vec<HibernateRule>,
}

impl LocalFlags {
    pub fn hibernation(&self, key: &ChatKey) -> Option<Hibernation> {
        let rules = self.hibernations.iter();
        let matching = rules.filter(|rule| rule.target.matches_chat(key));
        let found = matching.map(hibernation_of);
        found.max_by_key(|hibernation| hibernation.wake_at_unix)
    }

    pub fn workspace_wake(&self, provider: Provider, account: &str) -> Option<i64> {
        let rules = self.hibernations.iter();
        let matching = rules.filter(|rule| rule.target.matches_account(provider, account));
        matching.map(|rule| rule.wake_at_unix).max()
    }

    pub fn is_forever(&self, key: &ChatKey) -> bool {
        self.archive.is_kept(key)
    }
}

fn hibernation_of(rule: &HibernateRule) -> Hibernation {
    let workspace = matches!(rule.target, HibernateTarget::Workspace { .. });
    Hibernation {
        wake_at_unix: rule.wake_at_unix,
        workspace,
    }
}
