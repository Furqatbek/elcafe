import en from '../i18n/locales/en.json';

const lookup = (key) =>
  key.split('.').reduce((node, part) => (node == null ? undefined : node[part]), en);

/**
 * `t` for component tests: the real English bundle, with {{placeholders}} filled in. A key the
 * bundle lacks comes back as the key itself, which is what a user would see too — so a test that
 * looks for English text also notices a missing translation.
 */
export function t(key, options) {
  const found = lookup(key);
  const text = typeof found === 'string' ? found : typeof options === 'string' ? options : key;
  if (options === null || typeof options !== 'object') return text;
  return text.replace(/\{\{(\w+)\}\}/g, (_, name) => String(options[name]));
}

/** Drop-in for the react-i18next module: `vi.mock('react-i18next', async () => (await import('../test/englishI18n')).default)`. */
export default { useTranslation: () => ({ t }) };
