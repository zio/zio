// The data of Scaladoc's dynamic side menu. Scaladoc writes it as dynamicSideMenu.json up to Scala 3.9.0, and since
// 3.9.1 as scripts/dynamicSideMenu.js, which assigns it to a global so that it also loads from file:// URLs. The
// website serves both: zio's own API, and the API of libraries built with an older Scala 3.
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';

const JSON_FILE = 'dynamicSideMenu.json';
const SCRIPT_FILE = join('scripts', 'dynamicSideMenu.js');
const SCRIPT = /^dynamicSideMenuData = (\{.*\});?\s*$/s;

/** The side menu in the text of `file`, one of the two files above. */
export function parseSideMenu(file, text) {
  if (file === JSON_FILE) return JSON.parse(text);
  const json = SCRIPT.exec(text)?.[1];
  if (!json) throw new Error(`${file} no longer only assigns dynamicSideMenuData; update parseSideMenu`);
  return JSON.parse(json);
}

/** The text of `file` for `menu`: the reverse of `parseSideMenu`. */
export function renderSideMenu(file, menu) {
  const json = JSON.stringify(menu);
  return file === JSON_FILE ? json : `dynamicSideMenuData = ${json};`;
}

/** The side menu of the Scaladoc site in `dir`, and the file it's in, relative to `dir`. */
export async function readSideMenu(dir) {
  for (const file of [SCRIPT_FILE, JSON_FILE]) {
    const text = await readFile(join(dir, file), 'utf8').catch((e) => {
      if (e.code === 'ENOENT') return null;
      throw e;
    });
    if (text !== null) return { file, menu: parseSideMenu(file, text) };
  }
  throw new Error(`${dir} has neither ${SCRIPT_FILE} nor ${JSON_FILE}: was it built with -dynamic-side-menu?`);
}
