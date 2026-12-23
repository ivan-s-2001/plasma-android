/** The settings controllers of the live connection; like every other, they die with the profile. */
import { api, cache } from '../../components/session';
import { cached } from '../../components/store';
import { remote } from '../../remote';
import { draftsFor } from './drafts';
import { SectionForm, SettingsController, SyncController } from './logic';

export const settingsController = () => cached(cache, 'settings', () => new SettingsController(api));
export const sectionForm = (sectionId: string) => cached(cache, `settings:form:${sectionId}`, () =>
  new SectionForm(api, settingsController(), sectionId, draftsFor(remote.state.snapshot?.profile.activeId ?? '', sectionId)));
export const syncController = () => cached(cache, 'settings:sync', () => new SyncController(api));
