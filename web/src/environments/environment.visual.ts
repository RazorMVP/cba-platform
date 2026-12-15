// Visual-regression build only (`ng build --configuration production,visual`, restyle 1d):
// the production environment with the theme switch on, so the suite can open each screen in
// v1 and in v2 (?theme=v2) from one build. Never deployed.
import { environment as production } from './environment.prod';

export const environment = { ...production, themeSwitch: true };
