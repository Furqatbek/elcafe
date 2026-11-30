import { useCallback, useEffect, useRef, useState } from 'react';
import { useApiCall } from './useApiCall';

/**
 * A list the server filters and pages: what is being looked for, which page is on screen, and the
 * rows the server answered with.
 *
 *   const list = usePagedList(
 *     (query) => api.search(restaurantId, query).then((res) => res.data.data),
 *     { filters: { status: '', supplierId: '' }, deps: [restaurantId] },
 *   );
 *
 * `fetchPage` receives the query — the filters, `search`, a zero-based `page` and `size` — and
 * resolves to the server's page (`content`, `totalElements`, `totalPages`), or to null when there
 * is nothing to ask yet. It runs again whenever the query or one of `deps` changes, once per change.
 *
 * Three rules live here so that no screen has to remember them:
 *
 *  - Changing what is being looked for goes back to the first page. Page 4 of the old result is
 *    somewhere else in the new one, and usually nowhere.
 *  - The search box is not the search. `searchInput` follows the keyboard; the query follows only
 *    once the typing pauses, so a word costs one request rather than one per letter.
 *  - A page that has emptied is not the end of the list. When its last row is deleted, or stops
 *    matching, the list steps back to the last page that still exists instead of showing nothing.
 *
 * `filters` are the filters at rest, which is what `reset` returns to. `initial` overrides them for
 * the first request only, for a screen that opens already looking for something.
 */
export function usePagedList(
  fetchPage,
  { filters = {}, initial = {}, deps = [], pageSize = 20, debounceMs = 300 } = {},
) {
  const atRest = useRef(filters).current;
  const [searchInput, setSearchInput] = useState(() => initial.search ?? '');
  const [query, setQuery] = useState(() => ({
    ...atRest,
    ...initial,
    search: (initial.search ?? '').trim(),
    page: 0,
    size: pageSize,
  }));

  useEffect(() => {
    const search = searchInput.trim();
    if (search === query.search) return undefined;
    const timer = setTimeout(() => setQuery((q) => ({ ...q, search, page: 0 })), debounceMs);
    return () => clearTimeout(timer);
  }, [searchInput, query.search, debounceMs]);

  // Each answer is kept with the question it answers, so that "the server says this" can be told
  // from "the server said this, a moment ago, about something else".
  const { data: answer, loading, error, refetch } = useApiCall(
    async () => ({ query, page: await fetchPage(query) }),
    [query, ...deps],
  );
  const data = answer?.page ?? null;
  const answered = answer != null && answer.query === query;

  const lastPage = data ? Math.max((data.totalPages ?? 0) - 1, 0) : null;
  const pastTheEnd = answered && lastPage !== null && query.page > lastPage;
  useEffect(() => {
    if (pastTheEnd) setQuery((q) => (q.page > lastPage ? { ...q, page: lastPage } : q));
  }, [pastTheEnd, lastPage]);

  // Always lands on the first page, even when the value is the one already set: a caller clearing a
  // filter because the list's subject changed still needs to start from the top.
  const setFilter = useCallback((name, value) => {
    setQuery((q) => (q[name] === value && q.page === 0 ? q : { ...q, [name]: value, page: 0 }));
  }, []);

  const setPage = useCallback((page) => {
    const wanted = Math.max(0, page);
    setQuery((q) => (q.page === wanted ? q : { ...q, page: wanted }));
  }, []);

  const setSize = useCallback((size) => {
    setQuery((q) => (q.size === size ? q : { ...q, size, page: 0 }));
  }, []);

  // The page size is how the reader likes the table, not something being looked for: it stays.
  const reset = useCallback(() => {
    setSearchInput('');
    setQuery((q) => ({ ...atRest, search: '', page: 0, size: q.size }));
  }, [atRest]);

  // The failure is already in `error`, where the screen shows it; nothing is waiting on the promise.
  const reload = useCallback(() => refetch().catch(() => {}), [refetch]);

  // For after something was added: the newest rows are at the top, so show the top — asking again
  // whether or not the first page is the one already on screen.
  const reloadFromTop = useCallback(() => setQuery((q) => ({ ...q, page: 0 })), []);

  return {
    query,
    searchInput,
    setSearchInput,
    setFilter,
    setPage,
    setSize,
    reset,
    reload,
    reloadFromTop,
    isFiltered:
      searchInput.trim() !== '' || Object.keys(atRest).some((name) => query[name] !== atRest[name]),
    rows: data?.content ?? [],
    total: data?.totalElements ?? 0,
    totalPages: data?.totalPages ?? 0,
    // The server's whole answer, for whatever it sends beyond the rows — totals, for instance.
    result: data,
    // Loading from the moment the question changes — not only once the request for it has begun —
    // and, for a page that has emptied, until its replacement arrives. In neither case do the rows
    // on hand answer what is being asked, and "nothing found" would be the wrong thing to show.
    loading: loading || (!error && answer != null && (!answered || pastTheEnd)),
    error,
  };
}
