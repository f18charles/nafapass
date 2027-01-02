import { expect, test } from '@playwright/test';

test('free booking to gate admission', async ({ page }) => {
  await page.goto('/sign-in');
  await page.getByLabel('Email').fill('buyer@nafapass.test');
  await page.getByLabel('Password').fill('secret');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/account\/orders/);

  await page.goto('/');
  await page.getByRole('link', { name: /Nairobi Live/i }).click();
  await expect(page.getByRole('heading', { name: 'Nairobi Live' })).toBeVisible();
  await page.getByRole('button', { name: 'Increase General quantity' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();

  await page.getByLabel('Full name').fill('Amina Buyer');
  await page.getByLabel('Phone number').fill('0712345678');
  await page.getByLabel('ID or passport number').fill('ID-1234');
  await page.getByRole('button', { name: 'Send phone code' }).click();
  await page.getByLabel('Phone code').fill('123456');
  await page.getByRole('button', { name: 'Verify and continue' }).click();

  await expect(page).toHaveURL(/\/tickets\//);
  await expect(page.getByText('ABCDEFGH001', { exact: true })).toBeVisible();

  await page.getByRole('button', { name: 'Sign out' }).click();
  await page.goto('/sign-in');
  await page.getByLabel('Email').fill('gate@nafapass.test');
  await page.getByLabel('Password').fill('secret');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/gate/);

  await page.getByRole('link', { name: /Nairobi Live/i }).click();
  await page.getByLabel('Ticket code').fill('abcdefgh001');
  await page.getByRole('button', { name: 'Check ticket' }).click();
  await expect(page.getByRole('heading', { name: 'Admitted' })).toBeVisible();

  await page.getByRole('button', { name: 'Scan next ticket' }).click();
  await page.getByLabel('Ticket code').fill('ABCDEFGH001');
  await page.getByRole('button', { name: 'Check ticket' }).click();
  await expect(page.getByRole('heading', { name: 'Already used' })).toBeVisible();
});
