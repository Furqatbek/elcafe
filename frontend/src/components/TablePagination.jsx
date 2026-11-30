import { useTranslation } from 'react-i18next';

export const PAGE_SIZES = [10, 20, 50, 100];

const STEP_BUTTON =
  'px-3 py-1 border border-gray-300 rounded hover:bg-gray-100 disabled:opacity-50 disabled:cursor-not-allowed';

/**
 * The footer of a table the server pages: which rows are on screen, how many a page holds, and the
 * way to the other pages.
 *
 * `page` is zero-based, as the API counts; the reader sees pages numbered from one. Nothing is
 * rendered when there are no rows to page through.
 */
export default function TablePagination({
  page,
  size,
  totalElements,
  totalPages,
  onPageChange,
  onSizeChange,
  sizes = PAGE_SIZES,
}) {
  const { t } = useTranslation();

  if (!totalElements) return null;

  const lastPage = Math.max(totalPages - 1, 0);
  const current = Math.min(Math.max(page, 0), lastPage);
  const from = current * size + 1;
  const to = Math.min((current + 1) * size, totalElements);
  const atStart = current === 0;
  const atEnd = current === lastPage;
  // A size the list arrived with still has to be the selected option, listed or not.
  const sizeOptions = sizes.includes(size) ? sizes : [...sizes, size].sort((a, b) => a - b);

  return (
    <div className="bg-gray-50 px-6 py-3 border-t border-gray-200 flex flex-wrap items-center justify-between gap-3">
      <div className="flex flex-wrap items-center gap-4 text-sm text-gray-700">
        <span data-testid="pagination-range">
          {t('common.pagination.range', { from, to, total: totalElements })}
        </span>
        <select
          value={size}
          onChange={(e) => onSizeChange(Number(e.target.value))}
          aria-label={t('common.pagination.rowsPerPage')}
          className="px-2 py-1 border border-gray-300 rounded bg-white text-sm"
        >
          {sizeOptions.map((option) => (
            <option key={option} value={option}>
              {t('common.pagination.perPage', { size: option })}
            </option>
          ))}
        </select>
      </div>

      <nav className="flex items-center gap-2" aria-label={t('common.pagination.label')}>
        <button
          type="button"
          onClick={() => onPageChange(0)}
          disabled={atStart}
          aria-label={t('common.pagination.first')}
          title={t('common.pagination.first')}
          className={STEP_BUTTON}
        >
          «
        </button>
        <button
          type="button"
          onClick={() => onPageChange(current - 1)}
          disabled={atStart}
          aria-label={t('common.pagination.previous')}
          title={t('common.pagination.previous')}
          className={STEP_BUTTON}
        >
          ‹
        </button>
        <span className="px-4 py-1 text-sm text-gray-700" data-testid="pagination-page">
          {t('common.pagination.pageOf', { page: current + 1, pages: lastPage + 1 })}
        </span>
        <button
          type="button"
          onClick={() => onPageChange(current + 1)}
          disabled={atEnd}
          aria-label={t('common.pagination.next')}
          title={t('common.pagination.next')}
          className={STEP_BUTTON}
        >
          ›
        </button>
        <button
          type="button"
          onClick={() => onPageChange(lastPage)}
          disabled={atEnd}
          aria-label={t('common.pagination.last')}
          title={t('common.pagination.last')}
          className={STEP_BUTTON}
        >
          »
        </button>
      </nav>
    </div>
  );
}
