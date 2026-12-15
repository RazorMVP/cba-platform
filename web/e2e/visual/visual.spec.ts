import { expect, test } from '@playwright/test';
import { VISUAL_ROUTES } from './routes';
import { openScreen } from './screen';

/**
 * Full-page screenshot of every covered screen, compared pixel for pixel with the committed
 * baseline in __screenshots__/. Refactor PRs must leave every baseline unchanged; restyle PRs
 * update baselines and the reviewer looks at the diff images.
 *
 * Update baselines ONLY inside the Linux image: `npm run e2e:visual:update`.
 */
for (const route of VISUAL_ROUTES) {
  test(`looks unchanged: ${route.name}`, async ({ page }) => {
    await openScreen(page, route.path);
    await expect(page).toHaveScreenshot(`${route.name}.png`, { fullPage: true });
  });
}
