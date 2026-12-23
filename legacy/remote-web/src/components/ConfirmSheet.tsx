import { t } from '../i18n';
import Panel from './Panel';
import './panel.css';

/** A dangerous action is sent only from here, after the person agrees (design system 8.15). */
export default function ConfirmSheet(props: { title: string; text: string; action: string; onConfirm: () => void; onClose: () => void }) {
  return <Panel title={props.title} class="confirm" onClose={props.onClose}>
    <p class="panel-text">{props.text}</p>
    <div class="panel-actions">
      <button type="button" class="btn secondary grow" onClick={() => props.onClose()}>{t('cancel')}</button>
      <button type="button" class="btn secondary grow danger" onClick={() => props.onConfirm()}>{props.action}</button>
    </div>
  </Panel>;
}
