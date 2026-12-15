import { bootstrapApplication } from '@angular/platform-browser';
import { appConfig } from './app/app.config';
import { App } from './app/app';
import { applyTheme } from './app/core/theme/theme';

// Before the first render, so v2 never flashes v1 (restyle 1d).
applyTheme();

bootstrapApplication(App, appConfig)
  .catch((err) => console.error(err));
