import { useEffect } from 'react';
import { useHistory, useLocation } from '@docusaurus/router';

// Keeps links to sections that moved to another page working. A server redirect cannot do this, because the browser
// never sends the #anchor to the server, so the page that lost the sections renders this component with a map from
// each old anchor to the section's new path, for example { jitter: '/reference/schedule/timing-and-delays#jitter' }.
// An anchor that is not in the map is left alone.
export default function AnchorRedirects({ map }) {
  const { hash } = useLocation();
  const history = useHistory();
  useEffect(() => {
    const target = hash && map[decodeURIComponent(hash.slice(1))];
    if (target) history.replace(target);
  }, [hash, map, history]);
  return null;
}
