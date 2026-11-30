import { ChevronLeft, ChevronRight, ChevronsLeft, ChevronsRight } from 'lucide-react';
import { useTranslation } from 'react-i18next';

/**
 * Page numbers to show around the current one, with gaps collapsed.
 * Always includes the first and last page: [0, '…', 4, 5, 6, '…', 20].
 */
export function pageWindow(page, totalPages, spread = 1) {
  if (totalPages <= 0) return [];
  const wanted = new Set([0, totalPages - 1]);
  for (let p = page - spread; p <= page + spread; p += 1) {
    if (p >= 0 && p < totalPages) wanted.add(p);
  }
  const sorted = [...wanted].sort((a, b) => a - b);
  const out = [];
  sorted.forEach((p, i) => {
    if (i > 0) {
      const gap = p - sorted[i - 1];
      // A gap of exactly one hidden page is shown as that page, not as "…".
      if (gap === 2) out.push(p - 1);
      else if (gap > 2) out.push(`gap-${p}`);
    }
    out.push(p);
  });
  return out;
}

/**
 * Pager for a table. `page` is zero-based, to match what the API speaks.
 *
 * Works for both server-side paging (totalItems comes from the response) and
 * client-side paging (totalItems is the length of the filtered list).
 */
export default function Pagination({
  page,
  pageSize,
  totalItems,
  onPageChange,
  onPageSizeChange,
  pageSizeOptions = [10, 20, 50, 100],
  disabled = false,
}) {
  const { t } = useTranslation();
  const totalPages = Math.max(1, Math.ceil(totalItems / pageSize));
  const current = Math.min(Math.max(page, 0), totalPages - 1);
  const first = totalItems === 0 ? 0 : current * pageSize + 1;
  const last = Math.min(totalItems, (current + 1) * pageSize);

  const go = (p) => {
    const target = Math.min(Math.max(p, 0), totalPages - 1);
    if (target !== current) onPageChange(target);
  };

  const navButton =
    'p-1.5 rounded border border-gray-300 text-gray-600 hover:bg-gray-50 disabled:opacity-40 disabled:hover:bg-transparent disabled:cursor-not-allowed';

  return (
    <div className="flex flex-wrap items-center justify-between gap-3 px-4 py-3 border-t border-gray-200 bg-white text-sm text-gray-600">
      <div className="flex items-center gap-3">
        <span>
          {t('pagination.showing', 'Showing {{first}}–{{last}} of {{total}}', {
            first,
            last,
            total: totalItems,
          })}
        </span>
        {onPageSizeChange && (
          <label className="flex items-center gap-2">
            <span className="text-gray-500">{t('pagination.perPage', 'Per page')}</span>
            <select
              value={pageSize}
              disabled={disabled}
              onChange={(e) => onPageSizeChange(parseInt(e.target.value, 10))}
              className="px-2 py-1 border border-gray-300 rounded"
            >
              {pageSizeOptions.map((n) => (
                <option key={n} value={n}>{n}</option>
              ))}
            </select>
          </label>
        )}
      </div>

      <div className="flex items-center gap-1">
        <button type="button" className={navButton} onClick={() => go(0)}
          disabled={disabled || current === 0} title={t('pagination.first', 'First page')}>
          <ChevronsLeft size={16} />
        </button>
        <button type="button" className={navButton} onClick={() => go(current - 1)}
          disabled={disabled || current === 0} title={t('pagination.previous', 'Previous page')}>
          <ChevronLeft size={16} />
        </button>

        {pageWindow(current, totalPages).map((p) =>
          typeof p === 'string' ? (
            <span key={p} className="px-1 text-gray-400">…</span>
          ) : (
            <button
              key={p}
              type="button"
              disabled={disabled}
              onClick={() => go(p)}
              aria-current={p === current ? 'page' : undefined}
              className={`min-w-[2rem] px-2 py-1 rounded border ${
                p === current
                  ? 'bg-blue-600 border-blue-600 text-white'
                  : 'border-gray-300 text-gray-700 hover:bg-gray-50'
              }`}
            >
              {p + 1}
            </button>
          )
        )}

        <button type="button" className={navButton} onClick={() => go(current + 1)}
          disabled={disabled || current >= totalPages - 1} title={t('pagination.next', 'Next page')}>
          <ChevronRight size={16} />
        </button>
        <button type="button" className={navButton} onClick={() => go(totalPages - 1)}
          disabled={disabled || current >= totalPages - 1} title={t('pagination.last', 'Last page')}>
          <ChevronsRight size={16} />
        </button>
      </div>
    </div>
  );
}
