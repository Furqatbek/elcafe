import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, act } from '@testing-library/react';
import { usePagedList } from './usePagedList';

// The rules every server-paged list needs and no screen should have to restate: one request per
// change, any change of what is being looked for starts again from the first page, the search waits
// for the typing to pause, and a page that has emptied is not shown as an empty list.

const page = (content, totalElements = content.length, totalPages = totalElements ? 1 : 0) => ({
  content,
  totalElements,
  totalPages,
});

/** Lets the pending request finish, after moving the clock on by `ms`. */
const pass = (ms = 0) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });

/** The queries the list has asked for, in order. */
const asked = (fetchPage) => fetchPage.mock.calls.map(([query]) => query);
const lastAsked = (fetchPage) => asked(fetchPage).at(-1);

describe('usePagedList', () => {
  let fetchPage;

  beforeEach(() => {
    vi.useFakeTimers();
    // Plenty of pages, so that moving between them is never corrected by the list itself.
    fetchPage = vi.fn(async (query) => page([{ id: `row-${query.page}` }], 200, 10));
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  const mount = (options) =>
    renderHook(() => usePagedList(fetchPage, { filters: { status: '' }, ...options }));

  it('asks for the first page with the filters at rest, and hands back what the server said', async () => {
    const { result } = mount();
    expect(result.current.loading).toBe(true);

    await pass();

    expect(asked(fetchPage)).toEqual([{ status: '', search: '', page: 0, size: 20 }]);
    expect(result.current.loading).toBe(false);
    expect(result.current.rows).toEqual([{ id: 'row-0' }]);
    expect(result.current.total).toBe(200);
    expect(result.current.totalPages).toBe(10);
    expect(result.current.result).toEqual(page([{ id: 'row-0' }], 200, 10));
    expect(result.current.isFiltered).toBe(false);
  });

  it('asks once for another page, and not at all for the page already showing', async () => {
    const { result } = mount();
    await pass();

    act(() => result.current.setPage(3));
    await pass();
    expect(asked(fetchPage)).toHaveLength(2);
    expect(lastAsked(fetchPage)).toMatchObject({ page: 3 });

    act(() => result.current.setPage(3));
    await pass();
    expect(asked(fetchPage)).toHaveLength(2);
  });

  it('is loading in every render where the rows on hand are not the rows of the page asked for', async () => {
    // From the click itself, not from when the request gets under way: a render that says "page 4,
    // not loading" over the rows of page 1 shows the wrong rows as if they were the answer.
    const renders = [];
    const { result } = renderHook(() => {
      const list = usePagedList(fetchPage, { filters: { status: '' } });
      renders.push({ page: list.query.page, loading: list.loading, firstRow: list.rows[0]?.id });
      return list;
    });
    await pass();

    act(() => result.current.setPage(3));
    await pass();
    act(() => result.current.setFilter('status', 'PAID'));
    await pass();

    expect(renders.filter((render) => !render.loading && render.firstRow !== `row-${render.page}`)).toEqual([]);
    expect(renders.at(-1)).toEqual({ page: 0, loading: false, firstRow: 'row-0' });
  });

  it('goes back to the first page when a filter changes, in one request', async () => {
    const { result } = mount();
    await pass();
    act(() => result.current.setPage(4));
    await pass();

    act(() => result.current.setFilter('status', 'PAID'));
    await pass();

    expect(asked(fetchPage)).toHaveLength(3);
    expect(lastAsked(fetchPage)).toEqual({ status: 'PAID', search: '', page: 0, size: 20 });
    expect(result.current.isFiltered).toBe(true);
  });

  it('goes back to the first page even when the filter is set to what it already was', async () => {
    // A screen clears a filter this way when the list's subject changes — another restaurant, say.
    // The filter may already be clear; the list still has to start again from the top.
    const { result } = mount();
    await pass();
    act(() => result.current.setPage(4));
    await pass();

    act(() => result.current.setFilter('status', ''));
    await pass();

    expect(lastAsked(fetchPage)).toMatchObject({ status: '', page: 0 });
  });

  it('goes back to the first page when the page size changes', async () => {
    const { result } = mount();
    await pass();
    act(() => result.current.setPage(4));
    await pass();

    act(() => result.current.setSize(50));
    await pass();

    expect(lastAsked(fetchPage)).toMatchObject({ page: 0, size: 50 });
  });

  describe('searching', () => {
    it('shows what is typed at once, but asks only when the typing pauses — once for the word', async () => {
      const { result } = mount();
      await pass();
      act(() => result.current.setPage(2));
      await pass();
      fetchPage.mockClear();

      for (const typed of ['r', 'ri', 'ric', 'rice']) {
        act(() => result.current.setSearchInput(typed));
        expect(result.current.searchInput).toBe(typed);
        await pass(120); // still typing: each letter arrives before the pause is long enough
      }
      expect(fetchPage).not.toHaveBeenCalled();

      await pass(300);

      expect(asked(fetchPage)).toEqual([{ status: '', search: 'rice', page: 0, size: 20 }]);
    });

    it('does not treat spaces around the words as a different search', async () => {
      const { result } = mount();
      await pass();
      act(() => result.current.setSearchInput('rice'));
      await pass(300);
      fetchPage.mockClear();

      act(() => result.current.setSearchInput('rice '));
      await pass(300);

      expect(fetchPage).not.toHaveBeenCalled();
      expect(result.current.searchInput).toBe('rice ');
    });

    it('asks nothing when the box is back to what it was before the pause ran out', async () => {
      const { result } = mount();
      await pass();
      fetchPage.mockClear();

      act(() => result.current.setSearchInput('x'));
      await pass(100);
      act(() => result.current.setSearchInput(''));
      await pass(1000);

      expect(fetchPage).not.toHaveBeenCalled();
    });

    it('counts a search still being typed as a filter that can be reset', async () => {
      const { result } = mount();
      await pass();

      act(() => result.current.setSearchInput('ri'));

      expect(result.current.isFiltered).toBe(true);
    });
  });

  describe('reset', () => {
    it('returns to the filters at rest, empties the search, and keeps the page size', async () => {
      const { result } = mount({ filters: { status: '', startDate: '2026-11-01' } });
      await pass();
      act(() => result.current.setSize(50));
      act(() => result.current.setFilter('status', 'PAID'));
      act(() => result.current.setFilter('startDate', ''));
      act(() => result.current.setSearchInput('rice'));
      await pass(300);
      act(() => result.current.setPage(2));
      await pass();
      expect(result.current.isFiltered).toBe(true);

      act(() => result.current.reset());
      await pass(300);

      expect(lastAsked(fetchPage)).toEqual({
        status: '', startDate: '2026-11-01', search: '', page: 0, size: 50,
      });
      expect(result.current.searchInput).toBe('');
      expect(result.current.isFiltered).toBe(false);
    });

    it('drops a search that was typed but not yet sent', async () => {
      const { result } = mount();
      await pass();
      act(() => result.current.setSearchInput('rice'));
      await pass(100);

      act(() => result.current.reset());
      await pass(1000);

      expect(asked(fetchPage).map((query) => query.search)).not.toContain('rice');
    });
  });

  describe('a list opened already looking for something', () => {
    it('starts from the filters it was given, and resets to the filters at rest', async () => {
      const { result } = mount({
        filters: { status: '', startDate: '2026-11-01' },
        initial: { search: ' EXP-7 ', startDate: '' },
      });
      await pass();

      expect(asked(fetchPage)).toEqual([
        { status: '', startDate: '', search: 'EXP-7', page: 0, size: 20 },
      ]);
      expect(result.current.searchInput).toBe(' EXP-7 ');
      expect(result.current.isFiltered).toBe(true);

      act(() => result.current.reset());
      await pass(300);

      expect(lastAsked(fetchPage)).toEqual({
        status: '', startDate: '2026-11-01', search: '', page: 0, size: 20,
      });
    });
  });

  describe('a page that has emptied', () => {
    it('steps back to the last page that still exists instead of showing an empty list', async () => {
      // Page 3 of three, one row on it. The row is deleted: the server now has two pages.
      let pages = 3;
      fetchPage.mockImplementation(async (query) =>
        query.page < pages ? page([{ id: `row-${query.page}` }], pages * 20, pages) : page([], pages * 20, pages),
      );
      const { result } = mount();
      await pass();
      act(() => result.current.setPage(2));
      await pass();
      expect(result.current.rows).toEqual([{ id: 'row-2' }]);

      pages = 2;
      act(() => { result.current.reload(); });
      await pass();

      expect(lastAsked(fetchPage)).toMatchObject({ page: 1 });
      expect(result.current.query.page).toBe(1);
      expect(result.current.rows).toEqual([{ id: 'row-1' }]);
      expect(result.current.loading).toBe(false);
    });

    it('counts as loading, not as empty, until the page that exists has arrived', async () => {
      let release;
      fetchPage.mockImplementation((query) => {
        if (query.page === 2) return Promise.resolve(page([], 40, 2));
        if (query.page === 1) return new Promise((resolve) => { release = () => resolve(page([{ id: 'kept' }], 40, 2)); });
        return Promise.resolve(page([{ id: 'first' }], 60, 3));
      });
      const { result } = mount();
      await pass();
      act(() => result.current.setPage(2));
      await pass();

      // The server has answered "nothing on page 3" and the list is on its way to page 2.
      expect(result.current.rows).toEqual([]);
      expect(result.current.loading).toBe(true);

      await act(async () => { release(); });
      expect(result.current.loading).toBe(false);
      expect(result.current.rows).toEqual([{ id: 'kept' }]);
    });

    it('never says "settled, and empty" on the way — in any render, not only the last', async () => {
      // Between the server saying page 3 is gone and page 2 arriving there are renders in which the
      // rows on hand are no rows at all. Shown as an empty list, they flash "nothing found" at a
      // reader who has forty rows.
      let pages = 3;
      fetchPage.mockImplementation(async (query) =>
        query.page < pages ? page([{ id: `row-${query.page}` }], pages * 20, pages) : page([], pages * 20, pages),
      );
      const renders = [];
      const { result } = renderHook(() => {
        const list = usePagedList(fetchPage, { filters: { status: '' } });
        renders.push({ loading: list.loading, rows: list.rows.length });
        return list;
      });
      await pass();
      act(() => result.current.setPage(2));
      await pass();

      pages = 2;
      renders.length = 0;
      act(() => { result.current.reload(); });
      await pass();

      expect(renders.filter((render) => !render.loading && render.rows === 0)).toEqual([]);
      expect(renders.at(-1)).toEqual({ loading: false, rows: 1 });
    });

    it('lets the server say whether a page exists, not the answer to an earlier question', async () => {
      // One page when the list was loaded; three by now, because rows were added elsewhere. What
      // the list last heard is not grounds for refusing to go and look.
      let pages = 1;
      fetchPage.mockImplementation(async (query) =>
        query.page < pages ? page([{ id: `row-${query.page}` }], pages * 20, pages) : page([], pages * 20, pages),
      );
      const { result } = mount();
      await pass();

      pages = 3;
      act(() => result.current.setPage(2));
      await pass();

      expect(result.current.query.page).toBe(2);
      expect(result.current.rows).toEqual([{ id: 'row-2' }]);
    });

    it('goes back to the first page when nothing is left at all', async () => {
      let empty = false;
      fetchPage.mockImplementation(async (query) =>
        empty ? page([], 0, 0) : page([{ id: `row-${query.page}` }], 60, 3),
      );
      const { result } = mount();
      await pass();
      act(() => result.current.setPage(2));
      await pass();

      empty = true;
      act(() => { result.current.reload(); });
      await pass();

      expect(result.current.query.page).toBe(0);
      expect(result.current.rows).toEqual([]);
      expect(result.current.loading).toBe(false);
    });
  });

  describe('asking again', () => {
    it('reload asks for the same page again', async () => {
      const { result } = mount();
      await pass();
      act(() => result.current.setPage(3));
      await pass();

      act(() => { result.current.reload(); });
      await pass();

      expect(asked(fetchPage)).toHaveLength(3);
      expect(lastAsked(fetchPage)).toMatchObject({ page: 3 });
    });

    it('reloadFromTop asks for the first page, whether or not it is the one showing', async () => {
      const { result } = mount();
      await pass();

      act(() => result.current.reloadFromTop());
      await pass();
      expect(asked(fetchPage)).toHaveLength(2);
      expect(lastAsked(fetchPage)).toMatchObject({ page: 0 });

      act(() => result.current.setPage(3));
      await pass();
      act(() => result.current.reloadFromTop());
      await pass();
      expect(asked(fetchPage)).toHaveLength(4);
      expect(lastAsked(fetchPage)).toMatchObject({ page: 0 });
    });

    it('asks again when something the list depends on changes', async () => {
      const { rerender } = renderHook(
        ({ restaurantId }) => usePagedList(fetchPage, { filters: { status: '' }, deps: [restaurantId] }),
        { initialProps: { restaurantId: 1 } },
      );
      await pass();

      rerender({ restaurantId: 2 });
      await pass();
      expect(asked(fetchPage)).toHaveLength(2);

      rerender({ restaurantId: 2 });
      await pass();
      expect(asked(fetchPage)).toHaveLength(2);
    });
  });

  describe('when the request fails', () => {
    it('says so, keeps nothing hidden, and recovers on reload', async () => {
      fetchPage.mockRejectedValueOnce({ response: { status: 403, data: { error: 'TENANT_ACCESS_DENIED' } } });
      const { result } = mount();
      await pass();

      expect(result.current.error).toMatchObject({ code: 'TENANT_ACCESS_DENIED', status: 403 });
      expect(result.current.loading).toBe(false);
      expect(result.current.rows).toEqual([]);

      act(() => { result.current.reload(); });
      await pass();

      expect(result.current.error).toBeNull();
      expect(result.current.rows).toEqual([{ id: 'row-0' }]);
    });

    it('is a failure, not endless loading, when it happens after rows were already showing', async () => {
      const { result } = mount();
      await pass();
      fetchPage.mockRejectedValueOnce({ response: { status: 500, data: {} } });

      act(() => result.current.setPage(1));
      await pass();

      expect(result.current.error).toMatchObject({ status: 500 });
      expect(result.current.loading).toBe(false);
    });

    it('does not let a failed reload escape as an unhandled rejection', async () => {
      fetchPage.mockRejectedValue(new Error('offline'));
      const { result } = mount();
      await pass();

      let outcome;
      await act(async () => { outcome = await result.current.reload(); });

      expect(outcome).toBeUndefined();
      expect(result.current.error).toMatchObject({ code: 'NETWORK_ERROR' });
    });
  });

  it('has nothing to show, and is not loading, when there is nothing to ask yet', async () => {
    fetchPage.mockReturnValue(null); // no restaurant chosen, say
    const { result } = mount();
    await pass();

    expect(result.current.loading).toBe(false);
    expect(result.current.rows).toEqual([]);
    expect(result.current.total).toBe(0);
    expect(result.current.totalPages).toBe(0);
    expect(result.current.error).toBeNull();
  });
});
