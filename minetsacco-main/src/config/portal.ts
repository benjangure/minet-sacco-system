/**
 * True only for the real member portal: "/member" or "/member/...".
 * A plain startsWith('/member') also matches the STAFF pages "/members" and
 * "/member-transaction-history", which made the app use the member session there
 * and log staff out.
 */
export const isMemberPortalPath = (path: string = window.location.pathname): boolean =>
  path === '/member' || path.startsWith('/member/');
