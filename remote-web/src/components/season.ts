import { t } from '../i18n';
import { fill } from './format';

export const seasonName = (season: number) => season ? fill(t('seasonN'), { n: season }) : t('specials');
