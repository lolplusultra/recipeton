import { Component, Input } from '@angular/core';
import restaurant from '@iconify-icons/mdi/silverware-fork-knife';
import book from '@iconify-icons/mdi/book-open-page-variant-outline';
import bookmarkOutline from '@iconify-icons/mdi/bookmark-outline';
import bookmark from '@iconify-icons/mdi/bookmark';
import fridge from '@iconify-icons/mdi/fridge-outline';
import sync from '@iconify-icons/mdi/sync';
import hourglass from '@iconify-icons/mdi/timer-sand';
import checkCircle from '@iconify-icons/mdi/check-circle-outline';
import lock from '@iconify-icons/mdi/lock-outline';
import refresh from '@iconify-icons/mdi/refresh';
import alert from '@iconify-icons/mdi/alert-circle-outline';
import close from '@iconify-icons/mdi/close';
import pencil from '@iconify-icons/mdi/pencil-outline';
import search from '@iconify-icons/mdi/magnify';
import imageOff from '@iconify-icons/mdi/image-off-outline';
import check from '@iconify-icons/mdi/check';
import info from '@iconify-icons/mdi/information-outline';
import minus from '@iconify-icons/mdi/minus';
import plus from '@iconify-icons/mdi/plus';
import searchOff from '@iconify-icons/mdi/magnify-remove-outline';
import star from '@iconify-icons/mdi/star';
import starOutline from '@iconify-icons/mdi/star-outline';
import list from '@iconify-icons/mdi/format-list-bulleted';
import calendar from '@iconify-icons/mdi/calendar-week';

const icons = { restaurant, menu_book: book, bookmark_border: bookmarkOutline, bookmark,
  kitchen: fridge, sync, hourglass_empty: hourglass, check_circle_outline: checkCircle,
  lock_outline: lock, refresh, error_outline: alert, close, edit: pencil, search, image_not_supported: imageOff,
  check, info_outline: info, remove: minus, add: plus, search_off: searchOff, star, star_outline: starOutline, list, calendar };

/** Bundled SVGs: the main workflow makes no Google Fonts/internet requests. */
@Component({
  selector: 'app-local-icon',
  template: '<ic-icon [icon]="icon" [inline]="true"></ic-icon>',
  styles: [':host { display: inline-flex; width: 24px; height: 24px; font-size: 24px; flex-shrink: 0; align-items: center; justify-content: center; }'],
  host: { 'aria-hidden': 'true' },
})
export class LocalIconComponent {
  @Input() name = '';
  get icon() { return icons[this.name] || info; }
}
