import { For } from 'solid-js';
import { t } from '../i18n';
import { currentRoute, tabs } from '../router';
import Icon from './Icon';
import Link from './Link';

export default function NavBar() {
  return <nav class="tabs" aria-label={t('sections')}>
    <For each={tabs}>{tab => <Link href={`/${tab}`} current={currentRoute().tab === tab}>
      <Icon name={tab} filled={tab === 'now' || currentRoute().tab === tab && tab !== 'settings'} />{t(tab)}
    </Link>}</For>
  </nav>;
}
